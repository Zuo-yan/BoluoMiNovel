package main

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

type stubMailer struct {
	isConfigured bool
	err          error
	sent         []feedbackEmail
}

func (s *stubMailer) configured() bool { return s.isConfigured }

func (s *stubMailer) send(_ context.Context, msg feedbackEmail) error {
	s.sent = append(s.sent, msg)
	return s.err
}

func TestSchemaMigrationToV5PreservesData(t *testing.T) {
	// Case A: v1 -> v5
	pathV1 := filepath.Join(t.TempDir(), "v1.sqlite")
	v1, err := sql.Open("sqlite", pathV1)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := v1.Exec(accountSchema + `
		INSERT INTO account VALUES('acc-1');
		INSERT INTO identity VALUES('acc-1', 'google', 'sub-1', 'User One', NULL);
		INSERT INTO sync_clock VALUES('acc-1', 7);
		INSERT INTO record VALUES('acc-1', 'book/1', 7, 100, '{"title":"Test"}');
		PRAGMA user_version=1;
	`); err != nil {
		t.Fatal(err)
	}
	if err := v1.Close(); err != nil {
		t.Fatal(err)
	}

	db, err := openStore(pathV1)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()

	var version int
	if err := db.QueryRow("PRAGMA user_version").Scan(&version); err != nil || version != 5 {
		t.Fatalf("expected user_version=5 from v1, got %d %v", version, err)
	}
	var hasFeedback bool
	if err := db.QueryRow("SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE type='table' AND name='feedback')").Scan(&hasFeedback); err != nil || !hasFeedback {
		t.Fatalf("feedback table missing after v1->v5 migration: %v", err)
	}
	got, err := (accountStore{db, "acc-1"}).readPage(context.Background(), 0)
	if err != nil || got.Head != 7 || len(got.Changes) != 1 || string(got.Changes[0].Value) != `{"title":"Test"}` {
		t.Fatalf("v1 data lost or altered during v5 migration: %+v %v", got, err)
	}

	// Case B: v2 (without client_id/account_scope columns) -> v5
	pathV2 := filepath.Join(t.TempDir(), "v2.sqlite")
	v2, err := sql.Open("sqlite", pathV2)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := v2.Exec(accountSchema + `
		CREATE TABLE feedback (
			id TEXT PRIMARY KEY NOT NULL,
			created_at INTEGER NOT NULL,
			account_id TEXT NOT NULL DEFAULT '',
			provider TEXT NOT NULL DEFAULT '',
			category TEXT NOT NULL,
			content TEXT NOT NULL,
			contact TEXT NOT NULL DEFAULT '',
			app_version TEXT NOT NULL DEFAULT '',
			android_version TEXT NOT NULL DEFAULT '',
			device_model TEXT NOT NULL DEFAULT '',
			extra_context TEXT NOT NULL DEFAULT '',
			delivery_status TEXT NOT NULL,
			delivery_error TEXT NOT NULL DEFAULT ''
		);
		INSERT INTO feedback(id, created_at, category, content, delivery_status) VALUES('fb_old', 100, 'bug', 'old feedback', 'sent');
		PRAGMA user_version=2;
	`); err != nil {
		t.Fatal(err)
	}
	if err := v2.Close(); err != nil {
		t.Fatal(err)
	}

	db2, err := openStore(pathV2)
	if err != nil {
		t.Fatal(err)
	}
	defer db2.Close()
	if err := db2.QueryRow("PRAGMA user_version").Scan(&version); err != nil || version != 5 {
		t.Fatalf("expected user_version=5 from v2, got %d %v", version, err)
	}
	var hasIdx bool
	if err := db2.QueryRow("SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE type='index' AND name='idx_feedback_client_id')").Scan(&hasIdx); err != nil || !hasIdx {
		t.Fatalf("idx_feedback_client_id missing after v2->v5 migration: %v", err)
	}
	var oldContent string
	if err := db2.QueryRow("SELECT content FROM feedback WHERE id='fb_old'").Scan(&oldContent); err != nil || oldContent != "old feedback" {
		t.Fatalf("v2 feedback lost during v5 migration: %q %v", oldContent, err)
	}

	// Case C: v4 (account_id-scoped index, no account_scope column) -> v5
	pathV4 := filepath.Join(t.TempDir(), "v4.sqlite")
	v4, err := sql.Open("sqlite", pathV4)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := v4.Exec(accountSchema + `
		CREATE TABLE feedback (
			id TEXT PRIMARY KEY NOT NULL,
			created_at INTEGER NOT NULL,
			account_id TEXT NOT NULL DEFAULT '',
			provider TEXT NOT NULL DEFAULT '',
			category TEXT NOT NULL,
			content TEXT NOT NULL,
			contact TEXT NOT NULL DEFAULT '',
			app_version TEXT NOT NULL DEFAULT '',
			android_version TEXT NOT NULL DEFAULT '',
			device_model TEXT NOT NULL DEFAULT '',
			extra_context TEXT NOT NULL DEFAULT '',
			client_id TEXT NOT NULL DEFAULT '',
			delivery_status TEXT NOT NULL,
			delivery_error TEXT NOT NULL DEFAULT ''
		);
		CREATE UNIQUE INDEX idx_feedback_client_id ON feedback(account_id, client_id) WHERE client_id <> '';
		INSERT INTO feedback(id, created_at, account_id, category, content, client_id, delivery_status)
			VALUES('fb_v4_1', 200, 'acc-1', 'bug', 'v4 feedback 1', '550e8400-e29b-41d4-a716-446655440000', 'sent'),
			      ('fb_v4_2', 201, 'acc-2', 'bug', 'v4 feedback 2', '550e8400-e29b-41d4-a716-446655440000', 'sent');
		PRAGMA user_version=4;
	`); err != nil {
		t.Fatal(err)
	}
	if err := v4.Close(); err != nil {
		t.Fatal(err)
	}

	db4, err := openStore(pathV4)
	if err != nil {
		t.Fatal(err)
	}
	defer db4.Close()
	if err := db4.QueryRow("PRAGMA user_version").Scan(&version); err != nil || version != 5 {
		t.Fatalf("expected user_version=5 from v4, got %d %v", version, err)
	}
	var scope1, scope2 string
	if err := db4.QueryRow("SELECT account_scope FROM feedback WHERE id='fb_v4_1'").Scan(&scope1); err != nil || scope1 != "legacy:fb_v4_1" {
		t.Fatalf("expected legacy backfill scope for fb_v4_1, got %q %v", scope1, err)
	}
	if err := db4.QueryRow("SELECT account_scope FROM feedback WHERE id='fb_v4_2'").Scan(&scope2); err != nil || scope2 != "legacy:fb_v4_2" {
		t.Fatalf("expected legacy backfill scope for fb_v4_2, got %q %v", scope2, err)
	}
	// Anonymous submission with the same client_id MUST create a new row and NOT hit old logged-in rows.
	a4 := &authService{db: db4, tickets: map[string]loginTicket{}}
	a4.feedback = &feedbackService{db: db4, auth: a4, limiter: newFeedbackLimiter(), mailer: &multiChannelMailer{}}
	h4 := router(a4, nil)
	anonRes := httptest.NewRecorder()
	h4.ServeHTTP(anonRes, httptest.NewRequest(http.MethodPost, "/v1/feedback",
		strings.NewReader(`{"category":"bug","content":"匿名使用相同 client_id 不应命中历史已登录行","client_id":"550e8400-e29b-41d4-a716-446655440000"}`)))
	var anonOut struct {
		ID string `json:"id"`
	}
	readResponse(t, anonRes, http.StatusOK, &anonOut)
	if anonOut.ID == "fb_v4_1" || anonOut.ID == "fb_v4_2" {
		t.Fatalf("anonymous submission collided with legacy logged-in row: %s", anonOut.ID)
	}
}

func TestFeedbackValidationAnonymousAndAuthenticated(t *testing.T) {
	db := testDB(t)
	seedLegacyIdentity(t, db, "google", "g-sub")
	token := randomToken()
	longAccountID := "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789"
	if _, err := db.Exec("INSERT INTO account VALUES(?)", longAccountID); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec("INSERT INTO identity(account_id,provider,subject,name) VALUES(?,?,?,?)",
		longAccountID, "microsoft", "ms-sub", "Tester"); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec("INSERT INTO session VALUES(?,?,?,?)",
		digest(token), longAccountID, "microsoft", time.Now().Add(time.Hour).Unix()); err != nil {
		t.Fatal(err)
	}

	mailer := &stubMailer{isConfigured: true}
	a := &authService{db: db, tickets: map[string]loginTicket{}}
	a.feedback = &feedbackService{
		db:      db,
		auth:    a,
		limiter: newIPRateLimiter(rateWindow{limit: 100, window: time.Minute}),
		mailer:  mailer,
		to:      "dev@example.com",
		from:    "noreply@example.com",
	}
	handler := router(a, nil)

	post := func(authHeader string, body string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodPost, "/v1/feedback", strings.NewReader(body))
		if authHeader != "" {
			req.Header.Set("Authorization", authHeader)
		}
		res := httptest.NewRecorder()
		handler.ServeHTTP(res, req)
		return res
	}

	// Validation errors.
	if res := post("", `{"category":"other","content":"valid length"}`); res.Code != 400 {
		t.Fatalf("expected 400 for invalid category, got %d", res.Code)
	}
	if res := post("", `{"category":"bug","content":"hi"}`); res.Code != 400 {
		t.Fatalf("expected 400 for short content, got %d", res.Code)
	}
	if res := post("", `{"category":"bug","content":"valid feedback text","unknown":1}`); res.Code != 400 {
		t.Fatalf("expected 400 for unknown field, got %d", res.Code)
	}
	tooLong := strings.Repeat("字", 3001)
	if res := post("", `{"category":"suggestion","content":"`+tooLong+`"}`); res.Code != 400 {
		t.Fatalf("expected 400 for >3000 rune content, got %d", res.Code)
	}
	if res := post("", `{"category":"contact","content":"valid feedback text","contact":"`+strings.Repeat("a", 121)+`"}`); res.Code != 400 {
		t.Fatalf("expected 400 for >120 rune contact, got %d", res.Code)
	}

	// Invalid token must NOT block anonymous feedback.
	anonRes := post("Bearer invalid-token", `{"category":"bug","content":"阅读器夜间模式切换有闪屏问题\r\n请排查","contact":"qq12345\r\nBcc: evil@example.com","appVersion":"1.5.0\nEvil: 1","androidVersion":"15","deviceModel":"Pixel 9"}`)
	var anonOut struct {
		ID        string `json:"id"`
		Delivered bool   `json:"delivered"`
	}
	readResponse(t, anonRes, http.StatusOK, &anonOut)
	if !strings.HasPrefix(anonOut.ID, "fb_") || !anonOut.Delivered {
		t.Fatalf("unexpected anonymous feedback response: %+v", anonOut)
	}
	var dbAcc, dbProv, dbStatus, dbContact string
	if err := db.QueryRow("SELECT account_id, provider, delivery_status, contact FROM feedback WHERE id=?", anonOut.ID).
		Scan(&dbAcc, &dbProv, &dbStatus, &dbContact); err != nil {
		t.Fatal(err)
	}
	if dbAcc != "" || dbProv != "" || dbStatus != "sent" {
		t.Fatalf("unexpected DB state for anonymous feedback: acc=%q prov=%q status=%q", dbAcc, dbProv, dbStatus)
	}
	if strings.ContainsAny(dbContact, "\r\n") {
		t.Fatalf("control chars remained in contact: %q", dbContact)
	}
	if len(mailer.sent) != 1 || strings.ContainsAny(mailer.sent[0].Subject, "\r\n") {
		t.Fatalf("unexpected sent email: %+v", mailer.sent)
	}

	// Authenticated feedback attaches masked accountId & provider.
	authRes := post("Bearer "+token, `{"category":"suggestion","content":"希望能支持长按快速跳转到指定章节","extraContext":"书架页 -> 设置"}`)
	var authOut struct {
		ID        string `json:"id"`
		Delivered bool   `json:"delivered"`
	}
	readResponse(t, authRes, http.StatusOK, &authOut)
	if !authOut.Delivered {
		t.Fatal("expected authenticated feedback to be delivered")
	}
	if err := db.QueryRow("SELECT account_id, provider FROM feedback WHERE id=?", authOut.ID).Scan(&dbAcc, &dbProv); err != nil {
		t.Fatal(err)
	}
	if dbAcc != "AbCdEf...6789" || dbProv != "microsoft" {
		t.Fatalf("expected masked accountId and provider, got %q %q", dbAcc, dbProv)
	}
	if !strings.Contains(mailer.sent[1].Body, "AbCdEf...6789 (microsoft)") {
		t.Fatalf("email body did not include masked account/provider: %s", mailer.sent[1].Body)
	}
}

func TestFeedbackUnconfiguredAndFailedDeliveryStillPersist(t *testing.T) {
	db := testDB(t)
	a := &authService{db: db, tickets: map[string]loginTicket{}}
	// Case 1: unconfigured mailer.
	a.feedback = &feedbackService{
		db:      db,
		auth:    a,
		limiter: newFeedbackLimiter(),
		mailer:  &multiChannelMailer{},
	}
	handler := router(a, nil)

	res := httptest.NewRecorder()
	handler.ServeHTTP(res, httptest.NewRequest(http.MethodPost, "/v1/feedback",
		strings.NewReader(`{"category":"bug","content":"未配置邮箱时也应该安全持久化"}`)))
	var out struct {
		ID        string `json:"id"`
		Delivered bool   `json:"delivered"`
	}
	readResponse(t, res, http.StatusOK, &out)
	if out.Delivered {
		t.Fatal("expected delivered=false when mailer is unconfigured")
	}
	var status, errText string
	if err := db.QueryRow("SELECT delivery_status, delivery_error FROM feedback WHERE id=?", out.ID).Scan(&status, &errText); err != nil {
		t.Fatal(err)
	}
	if status != "stored_pending_mail" || errText != "" {
		t.Fatalf("expected stored_pending_mail, got status=%q err=%q", status, errText)
	}

	// Case 2: configured mailer returns raw error with sensitive email; only safe code is stored.
	a.feedback.mailer = &stubMailer{isConfigured: true, err: errors.New("dial tcp 1.2.3.4:465: recipient secret@example.com refused")}
	a.feedback.to = "dev@example.com"
	a.feedback.from = "noreply@example.com"
	res2 := httptest.NewRecorder()
	handler.ServeHTTP(res2, httptest.NewRequest(http.MethodPost, "/v1/feedback",
		strings.NewReader(`{"category":"contact","content":"发信失败时也应返回200并记录脱敏错误码"}`)))
	readResponse(t, res2, http.StatusOK, &out)
	if out.Delivered {
		t.Fatal("expected delivered=false when mail fails")
	}
	if err := db.QueryRow("SELECT delivery_status, delivery_error FROM feedback WHERE id=?", out.ID).Scan(&status, &errText); err != nil {
		t.Fatal(err)
	}
	if status != "failed" || errText != "mail_delivery_failed" || strings.Contains(errText, "secret@example.com") {
		t.Fatalf("expected sanitized failed error code, got status=%q err=%q", status, errText)
	}
}

func TestFeedbackResendMailerHTTP(t *testing.T) {
	var gotAuth string
	var gotPayload map[string]any
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotAuth = r.Header.Get("Authorization")
		body, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(body, &gotPayload)
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"id":"resend-msg-1"}`))
	}))
	defer srv.Close()

	m := &resendMailer{endpoint: srv.URL, apiKey: "re_test_key", http: srv.Client()}
	err := m.send(context.Background(), feedbackEmail{
		From:    "noreply@example.com",
		To:      "dev@example.com",
		Subject: "Test Subject\r\nBcc: evil@example.com",
		Body:    "Feedback content",
	})
	if err != nil {
		t.Fatalf("resend send failed: %v", err)
	}
	if gotAuth != "Bearer re_test_key" {
		t.Fatalf("unexpected Authorization header: %q", gotAuth)
	}
	if sub, _ := gotPayload["subject"].(string); strings.ContainsAny(sub, "\r\n") {
		t.Fatalf("CRLF was not stripped from subject: %q", sub)
	}

	errSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusBadGateway)
		_, _ = w.Write([]byte(`{"message":"internal leak secret@example.com"}`))
	}))
	defer errSrv.Close()
	mErr := &resendMailer{endpoint: errSrv.URL, apiKey: "re_test_key", http: errSrv.Client()}
	sendErr := mErr.send(context.Background(), feedbackEmail{From: "a@b.com", To: "c@d.com", Subject: "s", Body: "b"})
	if sendErr == nil || safeMailErrorCode(sendErr) != "resend_http_5xx" || strings.Contains(sendErr.Error(), "secret@example.com") {
		t.Fatalf("expected sanitized resend_http_5xx, got %v", sendErr)
	}
}

func TestFeedbackIdempotencyClientID(t *testing.T) {
	db := testDB(t)
	tokA, tokB := randomToken(), randomToken()
	// Two accounts whose maskAccountID prefixes/suffixes intentionally collide ("AccSam...7890")
	// MUST still remain isolated via account_scope = digest(accountID).
	for _, acc := range []struct {
		id, prov, tok string
	}{
		{"AccSamePrefix_A_7890", "google", tokA},
		{"AccSamePrefix_B_7890", "microsoft", tokB},
	} {
		if _, err := db.Exec("INSERT INTO account VALUES(?)", acc.id); err != nil {
			t.Fatal(err)
		}
		if _, err := db.Exec("INSERT INTO identity(account_id,provider,subject,name) VALUES(?,?,?,?)",
			acc.id, acc.prov, "sub-"+acc.id, acc.id); err != nil {
			t.Fatal(err)
		}
		if _, err := db.Exec("INSERT INTO session VALUES(?,?,?,?)",
			digest(acc.tok), acc.id, acc.prov, time.Now().Add(time.Hour).Unix()); err != nil {
			t.Fatal(err)
		}
	}

	mailer := &stubMailer{isConfigured: true}
	a := &authService{db: db, tickets: map[string]loginTicket{}}
	a.feedback = &feedbackService{
		db:      db,
		auth:    a,
		limiter: newIPRateLimiter(rateWindow{limit: 100, window: time.Minute}),
		mailer:  mailer,
		to:      "dev@example.com",
		from:    "noreply@example.com",
	}
	handler := router(a, nil)

	// Invalid and too-short client_ids rejected.
	for _, badBody := range []string{
		`{"category":"bug","content":"非法 client_id 校验测试","client_id":"bad id!"}`,
		`{"category":"bug","content":"过短 client_id 校验测试","client_id":"short-id-123"}`,
	} {
		badRes := httptest.NewRecorder()
		handler.ServeHTTP(badRes, httptest.NewRequest(http.MethodPost, "/v1/feedback", strings.NewReader(badBody)))
		if badRes.Code != http.StatusBadRequest {
			t.Fatalf("expected 400 for invalid client_id %s, got %d", badBody, badRes.Code)
		}
	}

	const sharedCID = "550e8400-e29b-41d4-a716-446655440000"
	submit := func(token string) (string, bool) {
		req := httptest.NewRequest(http.MethodPost, "/v1/feedback",
			strings.NewReader(`{"category":"bug","content":"重复提交幂等键测试正文","client_id":"`+sharedCID+`"}`))
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		res := httptest.NewRecorder()
		handler.ServeHTTP(res, req)
		var out struct {
			ID        string `json:"id"`
			Delivered bool   `json:"delivered"`
		}
		readResponse(t, res, http.StatusOK, &out)
		return out.ID, out.Delivered
	}

	// Anonymous submission and retry.
	anonID1, anonDel1 := submit("")
	anonID2, anonDel2 := submit("")
	if !anonDel1 || !anonDel2 || anonID1 != anonID2 || len(mailer.sent) != 1 {
		t.Fatalf("anonymous idempotent retry failed: %q vs %q, sent=%d", anonID1, anonID2, len(mailer.sent))
	}

	// Account A with same client_id must create its own record and not collide with anonymous or Account B.
	idA1, delA1 := submit(tokA)
	idA2, delA2 := submit(tokA)
	if !delA1 || !delA2 || idA1 != idA2 || idA1 == anonID1 || len(mailer.sent) != 2 {
		t.Fatalf("account A idempotency failed: %q vs %q, anon=%q, sent=%d", idA1, idA2, anonID1, len(mailer.sent))
	}

	// Account B with same client_id must create a third distinct record.
	idB1, delB1 := submit(tokB)
	if !delB1 || idB1 == anonID1 || idB1 == idA1 || len(mailer.sent) != 3 {
		t.Fatalf("account B isolation failed: idB=%q, idA=%q, anon=%q, sent=%d", idB1, idA1, anonID1, len(mailer.sent))
	}

	var count int
	if err := db.QueryRow("SELECT COUNT(*) FROM feedback WHERE client_id=?", sharedCID).Scan(&count); err != nil || count != 3 {
		t.Fatalf("expected 3 separate rows across anonymous/A/B, got %d %v", count, err)
	}
}

func TestSMTP587RejectsPlaintextWithoutSTARTTLS(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()

	done := make(chan struct{})
	go func() {
		defer close(done)
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		_, _ = conn.Write([]byte("220 mock.smtp.local ESMTP\r\n"))
		buf := make([]byte, 512)
		for {
			n, err := conn.Read(buf)
			if err != nil || n == 0 {
				return
			}
			line := string(buf[:n])
			if strings.HasPrefix(line, "EHLO") || strings.HasPrefix(line, "HELO") {
				_, _ = conn.Write([]byte("250-mock.smtp.local\r\n250 PIPELINING\r\n"))
			} else if strings.HasPrefix(line, "QUIT") {
				_, _ = conn.Write([]byte("221 Bye\r\n"))
				return
			} else {
				_, _ = conn.Write([]byte("502 unrecognized\r\n"))
			}
		}
	}()

	_, port, _ := net.SplitHostPort(ln.Addr().String())
	m := &smtpMailer{host: "127.0.0.1", port: port, user: "u", pass: "p"}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	sendErr := m.send(ctx, feedbackEmail{
		From:    "noreply@example.com",
		To:      "dev@example.com",
		Subject: "Test",
		Body:    "Hello",
	})
	<-done
	if sendErr == nil || safeMailErrorCode(sendErr) != "smtp_starttls_unsupported" {
		t.Fatalf("expected smtp_starttls_unsupported, got %v", sendErr)
	}
}

func TestFeedbackIPRateLimit(t *testing.T) {
	db := testDB(t)
	now := time.Date(2026, 12, 2, 10, 0, 0, 0, time.UTC)
	limiter := newFeedbackLimiter()
	limiter.now = func() time.Time { return now }

	a := &authService{db: db, tickets: map[string]loginTicket{}}
	a.feedback = &feedbackService{
		db:      db,
		auth:    a,
		limiter: limiter,
		mailer:  &multiChannelMailer{},
	}
	handler := router(a, nil)

	submit := func(ip string) int {
		req := httptest.NewRequest(http.MethodPost, "/v1/feedback",
			strings.NewReader(`{"category":"bug","content":"测试限流功能是否正常触发"}`))
		req.Header.Set("X-Forwarded-For", ip)
		res := httptest.NewRecorder()
		handler.ServeHTTP(res, req)
		return res.Code
	}

	for i := 0; i < 5; i++ {
		if code := submit("198.51.100.42"); code != http.StatusOK {
			t.Fatalf("request %d expected 200, got %d", i+1, code)
		}
	}
	if code := submit("198.51.100.42"); code != http.StatusTooManyRequests {
		t.Fatalf("6th request within 10m expected 429, got %d", code)
	}
	if code := submit("198.51.100.43"); code != http.StatusOK {
		t.Fatalf("different IP expected 200, got %d", code)
	}

	// Advance 11 minutes at a time until 20/day limit is reached.
	for batch := 0; batch < 3; batch++ {
		now = now.Add(11 * time.Minute)
		for i := 0; i < 5; i++ {
			if code := submit("198.51.100.42"); code != http.StatusOK {
				t.Fatalf("batch %d req %d expected 200, got %d", batch, i, code)
			}
		}
	}
	now = now.Add(11 * time.Minute)
	if code := submit("198.51.100.42"); code != http.StatusTooManyRequests {
		t.Fatalf("21st request within 24h expected 429, got %d", code)
	}
}
