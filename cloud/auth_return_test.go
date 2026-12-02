package main

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestResumeAuthorizationWithoutOpeningAppLink(t *testing.T) {
	mobileProof, attempt := randomToken(), randomToken()
	db := testDB(t)
	seedLegacyIdentity(t, db, "google", "g-sub")
	auth := &authService{
		db:     db,
		origin: "https://novel-sync.zuoyan.shop",
		attempts: map[string]authAttempt{
			attempt: {provider: "google", proof: digest(mobileProof), deadline: time.Now().Add(time.Minute)},
		},
		tickets: make(map[string]loginTicket),
	}
	handle := router(auth, nil)
	request := func(method, path string, fields map[string]string) *httptest.ResponseRecorder {
		content, _ := json.Marshal(fields)
		req := httptest.NewRequest(method, path, strings.NewReader(string(content)))
		req.Header.Set("User-Agent", "Mozilla/5.0 (Linux; Android 15) Chrome/131.0")
		result := httptest.NewRecorder()
		handle.ServeHTTP(result, req)
		return result
	}
	poll := func(proof string) *httptest.ResponseRecorder {
		return request(http.MethodPost, "/v1/auth/result", map[string]string{"attempt": attempt, "verifier": proof})
	}
	if result := poll(mobileProof); result.Code != http.StatusAccepted {
		t.Fatalf("want pending, got %d", result.Code)
	}
	if result := poll(randomToken()); result.Code != http.StatusForbidden {
		t.Fatalf("mismatched device proof got %d", result.Code)
	}
	ticket := auth.finishAttempt(attempt, accountSession{legacyAccountID, "google"})
	if !isToken(ticket) {
		t.Fatal("callback result has no ticket")
	}
	if result := poll(mobileProof); result.Code != http.StatusOK || !strings.Contains(result.Body.String(), ticket) {
		t.Fatalf("approved result was unavailable: %d", result.Code)
	}

	browser := request(http.MethodGet, "/app/auth?ticket="+ticket, nil)
	if !strings.Contains(browser.Body.String(), "手动切回") {
		t.Fatal("the browser fallback did not describe how to resume")
	}
	opener := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodGet, "/oauth/google/callback", nil)
	req.Header.Set("User-Agent", "Mozilla/5.0 (Linux; Android 15) Chrome/131.0")
	auth.renderReturn(opener, req, ticket, true)
	for _, part := range []string{"intent://novel-sync.zuoyan.shop/app/auth", "package=com.novelai.assistant", "手动切回"} {
		if !strings.Contains(opener.Body.String(), part) {
			t.Fatalf("missing browser return fragment %q", part)
		}
	}

	exchange := func(proof string) *httptest.ResponseRecorder {
		return request(http.MethodPost, "/v1/auth/exchange", map[string]string{"ticket": ticket, "verifier": proof})
	}
	first := exchange(mobileProof)
	if exchange(randomToken()).Code != http.StatusForbidden || first.Code != http.StatusOK {
		t.Fatal("ticket was not bound to the originating device proof")
	}
	retry := exchange(mobileProof)
	if retry.Code != http.StatusOK || retry.Body.String() != first.Body.String() || poll(mobileProof).Code != http.StatusOK {
		t.Fatal("the original device could not recover its session after losing the response")
	}
	var sessions int
	if err := db.QueryRow("SELECT COUNT(*) FROM session").Scan(&sessions); err != nil || sessions != 1 {
		t.Fatal("the proof created more than one session")
	}
}

func TestMeProfilesAndProviderAvatarSelection(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	a := &authService{db: db, tickets: map[string]loginTicket{}}
	seedLegacyIdentity(t, db, "google", "g-sub")
	googleAvatar := []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 0}
	msAvatar := []byte{0xff, 0xd8, 0xff, 0xe0, 0, 16, 'J', 'F', 'I', 'F', 0}
	if _, err := db.ExecContext(ctx, "UPDATE identity SET name=?, avatar=? WHERE provider='google'", "Google Nick", googleAvatar); err != nil {
		t.Fatal(err)
	}
	proof, ticket := randomToken(), randomToken()
	a.tickets[ticket] = loginTicket{proof: digest(proof), session: accountSession{legacyAccountID, "google"}, deadline: time.Now().Add(time.Minute)}
	handler := router(a, nil)
	exReq := httptest.NewRequest(http.MethodPost, "/v1/auth/exchange", strings.NewReader(`{"ticket":"`+ticket+`","verifier":"`+proof+`"}`))
	exRes := httptest.NewRecorder()
	handler.ServeHTTP(exRes, exReq)
	var exBody map[string]string
	if exRes.Code != http.StatusOK || json.Unmarshal(exRes.Body.Bytes(), &exBody) != nil {
		t.Fatalf("exchange failed: %d", exRes.Code)
	}
	token := exBody["token"]
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "microsoft", bindingSession: token}, "ms-sub"); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, "UPDATE identity SET name=?, avatar=? WHERE provider='microsoft'", "MS Nick", msAvatar); err != nil {
		t.Fatal(err)
	}

	meReq := httptest.NewRequest(http.MethodGet, "/v1/me", nil)
	meReq.Header.Set("Authorization", "Bearer "+token)
	meRes := httptest.NewRecorder()
	handler.ServeHTTP(meRes, meReq)
	var me profile
	if meRes.Code != http.StatusOK || json.Unmarshal(meRes.Body.Bytes(), &me) != nil {
		t.Fatalf("me failed: %d", meRes.Code)
	}
	if len(me.Profiles) != 2 || me.Profiles[0].Provider != "google" || me.Profiles[0].Name != "Google Nick" ||
		me.Profiles[1].Provider != "microsoft" || me.Profiles[1].Name != "MS Nick" {
		t.Fatalf("unexpected profiles: %+v", me.Profiles)
	}

	getAvatar := func(query string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodGet, "/v1/avatar"+query, nil)
		req.Header.Set("Authorization", "Bearer "+token)
		res := httptest.NewRecorder()
		handler.ServeHTTP(res, req)
		return res
	}
	if res := getAvatar("?provider=microsoft"); res.Code != http.StatusOK || string(res.Body.Bytes()) != string(msAvatar) {
		t.Fatalf("microsoft avatar mismatch: %d", res.Code)
	}
	if res := getAvatar("?provider=google"); res.Code != http.StatusOK || string(res.Body.Bytes()) != string(googleAvatar) {
		t.Fatalf("google avatar mismatch: %d", res.Code)
	}
	if res := getAvatar("?provider=unknown"); res.Code != http.StatusBadRequest {
		t.Fatalf("invalid provider query got %d", res.Code)
	}
}
