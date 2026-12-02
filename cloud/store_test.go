package main

import (
	"context"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func testDB(t *testing.T) *sql.DB {
	t.Helper()
	db, err := openStore(filepath.Join(t.TempDir(), "test.sqlite"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	seedLegacyAccount(t, db)
	return db
}

func seedLegacyAccount(t *testing.T, db *sql.DB) {
	t.Helper()
	for _, statement := range []string{"INSERT INTO account VALUES(?)", "INSERT INTO sync_clock VALUES(?,0)"} {
		if _, err := db.Exec(statement, legacyAccountID); err != nil {
			t.Fatal(err)
		}
	}
}

func seedLegacyIdentity(t *testing.T, db *sql.DB, provider, subject string) {
	t.Helper()
	if _, err := db.Exec("INSERT INTO identity(account_id,provider,subject,name) VALUES(?,?,?,?)",
		legacyAccountID, provider, subject, provider); err != nil {
		t.Fatal(err)
	}
}

func change(op, key string, base, stamp int64, value string) mutation {
	return mutation{Op: "00000000-0000-0000-0000-0000000000" + op, Key: key, Base: base, Stamp: stamp, Value: json.RawMessage(value)}
}

func write(t *testing.T, db *sql.DB, changes ...mutation) {
	t.Helper()
	if err := (accountStore{db, legacyAccountID}).writeBatch(context.Background(), pushPayload{Changes: changes}); err != nil {
		t.Fatal(err)
	}
}

func TestConcurrentClientsPreserveDraftAndPreventResurrection(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	first := change("01", "project/p", 0, 10, `{"title":"本机草稿"}`)
	write(t, db, first)
	write(t, db, first) // confirmation was lost in transit
	write(t, db, change("02", "project/p", 0, 20, `{"title":"另一份草稿"}`))
	write(t, db, change("03", "bookmark/b", 0, 20, `{"title":"测试书签"}`))
	write(t, db, change("04", "bookmark/b", 3, 30, `null`))
	write(t, db, change("05", "bookmark/b", 3, 40, `{"title":"离线旧数据"}`))
	snapshot, err := (accountStore{db, legacyAccountID}).readPage(ctx, 0)
	if err != nil || snapshot.Head != 4 || len(snapshot.Changes) != 3 {
		t.Fatalf("unexpected snapshot: %+v, %v", snapshot, err)
	}
	if !strings.HasPrefix(snapshot.Changes[1].Key, "conflict/") || snapshot.Changes[2].Value != nil {
		t.Fatalf("expected conflict copy and tombstone: %+v", snapshot.Changes)
	}
	stale := int64(1)
	if err := (accountStore{db, legacyAccountID}).writeBatch(ctx, pushPayload{Preview: &stale}); !errors.Is(err, errChanged) {
		t.Fatal("stale preview was accepted")
	}
}

func TestProgressAndVaultConflict(t *testing.T) {
	db := testDB(t)
	write(t, db, change("01", "progress/sf:20", 0, 20, `{"index":10}`))
	write(t, db, change("02", "progress/sf:20", 0, 19, `{"index":8}`))
	write(t, db, change("03", "vault/root", 0, 20, `{"opaque":"fixture"}`))
	ctx := context.Background()
	stale := change("04", "vault/root", 0, 25, `{"opaque":"second"}`)
	if err := (accountStore{db, legacyAccountID}).writeBatch(ctx, pushPayload{Changes: []mutation{stale}}); !errors.Is(err, errChanged) {
		t.Fatal("stale vault overwrite accepted")
	}
	staleReset := change("05", "vault/root", 0, 26, `null`)
	if err := (accountStore{db, legacyAccountID}).writeBatch(ctx, pushPayload{Changes: []mutation{staleReset}}); !errors.Is(err, errChanged) {
		t.Fatal("stale vault reset accepted")
	}
	if validateChange(change("06", "vault/root", 0, 20, `{"apiKey":"plaintext-fixture"}`)) {
		t.Fatal("plaintext accepted in the vault type")
	}
	p, err := (accountStore{db, legacyAccountID}).readPage(ctx, 0)
	if err != nil || p.Head != 2 || string(p.Changes[0].Value) != `{"index":10}` {
		t.Fatalf("bad progress or vault state: %+v %v", p, err)
	}
}

func TestTwoAuthorizedSessionsAndOneTimeProof(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	a := &authService{db: db, tickets: map[string]loginTicket{}}
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "google"}, "unknown"); err == nil {
		t.Fatal("open registration")
	}
	seedLegacyIdentity(t, db, "google", "owner-google")
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "google"}, "owner-google"); err != nil {
		t.Fatal(err)
	}
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "google"}, "other-google"); err == nil {
		t.Fatal("enrollment replaced owner")
	}
	request := func(router http.Handler, method, path, token, body string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		if token != "" {
			r.Header.Set("Authorization", "Bearer "+token)
		}
		w := httptest.NewRecorder()
		router.ServeHTTP(w, r)
		return w
	}
	handler := router(a, nil)
	signIn := func(provider string) string {
		t.Helper()
		proof, ticket := randomToken(), randomToken()
		a.tickets[ticket] = loginTicket{proof: digest(proof), session: accountSession{legacyAccountID, provider}, deadline: time.Now().Add(time.Minute)}
		wrong := request(handler, "POST", "/v1/auth/exchange", "", `{"ticket":"`+ticket+`","verifier":"`+randomToken()+`"}`)
		if wrong.Code != 403 {
			t.Fatal("invalid proof accepted")
		}
		body := `{"ticket":"` + ticket + `","verifier":"` + proof + `"}`
		ok := request(handler, "POST", "/v1/auth/exchange", "", body)
		var decoded map[string]string
		if ok.Code != 200 || json.Unmarshal(ok.Body.Bytes(), &decoded) != nil {
			t.Fatal("valid ticket rejected")
		}
		if retried := request(handler, "POST", "/v1/auth/exchange", "", body); retried.Code != 200 || retried.Body.String() != ok.Body.String() {
			t.Fatal("ticket retry did not recover the original session")
		}
		return decoded["token"]
	}
	google := signIn("google")
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "microsoft", bindingSession: google}, "owner-ms"); err != nil {
		t.Fatal(err)
	}
	ms := signIn("microsoft")
	if request(handler, "GET", "/v1/sync?after=0", "", "").Code != 401 {
		t.Fatal("anonymous read accepted")
	}
	body, _ := json.Marshal(pushPayload{Changes: []mutation{change("24", "book/b", 0, 40, `{"title":"fixture"}`)}})
	if request(handler, "POST", "/v1/sync", google, string(body)).Code != 204 {
		t.Fatal("sync push denied")
	}
	read := request(handler, "GET", "/v1/sync?after=0", ms, "")
	if read.Code != 200 || !strings.Contains(read.Body.String(), "fixture") {
		t.Fatal("other linked session did not see record")
	}
	if request(handler, "POST", "/v1/auth/logout", google, "").Code != 204 {
		t.Fatal("logout failed")
	}
	if request(handler, "GET", "/v1/sync?after=0", google, "").Code != 401 {
		t.Fatal("revoked session still accepted")
	}
	if request(handler, "GET", "/v1/sync?after=0", ms, "").Code != 200 {
		t.Fatal("logout revoked an unrelated session")
	}
}

func TestBackupCanBeOpenedAndRead(t *testing.T) {
	db := testDB(t)
	write(t, db, change("01", "book/b", 0, 10, `{"title":"fixture"}`))
	path := filepath.Join(t.TempDir(), "backup.sqlite")
	if err := backup(context.Background(), db, path); err != nil {
		t.Fatal(err)
	}
	restored, err := openStore(path)
	if err != nil {
		t.Fatal(err)
	}
	defer restored.Close()
	p, err := (accountStore{restored, legacyAccountID}).readPage(context.Background(), 0)
	if err != nil || p.Head != 1 || len(p.Changes) != 1 {
		t.Fatalf("backup did not restore: %+v %v", p, err)
	}
}

func TestVaultV2ValidationAndSharedVaultKey(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	nonce := base64.RawURLEncoding.EncodeToString(make([]byte, 12))
	cipher := base64.RawURLEncoding.EncodeToString(make([]byte, 32))
	validV2 := `{"version":2,"generation":"00000000-0000-0000-0000-000000000001","encrypted":{"nonce":"` + nonce + `","ciphertext":"` + cipher + `"}}`
	if !validateChange(change("01", "vault/root", 0, 10, validV2)) {
		t.Fatal("valid v2 vault envelope rejected")
	}
	if validateChange(change("02", "vault/root", 0, 10, `{"version":2,"generation":"00000000-0000-0000-0000-000000000001","apiKey":"plain"}`)) {
		t.Fatal("plaintext v2 vault accepted")
	}
	if validateChange(change("03", "vault/root", 0, 10, `{"version":2,"generation":"00000000-0000-0000-0000-000000000001","salt":"bad","encrypted":{"nonce":"`+nonce+`","ciphertext":"`+cipher+`"}}`)) {
		t.Fatal("v2 vault with salt accepted")
	}

	a := &authService{db: db, tickets: map[string]loginTicket{}}
	seedLegacyIdentity(t, db, "google", "owner-google")
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "google"}, "owner-google"); err != nil {
		t.Fatal(err)
	}
	handler := router(a, nil)
	signIn := func(provider string) string {
		proof, ticket := randomToken(), randomToken()
		a.tickets[ticket] = loginTicket{proof: digest(proof), session: accountSession{legacyAccountID, provider}, deadline: time.Now().Add(time.Minute)}
		req := httptest.NewRequest(http.MethodPost, "/v1/auth/exchange", strings.NewReader(`{"ticket":"`+ticket+`","verifier":"`+proof+`"}`))
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, req)
		var out map[string]string
		if w.Code != http.StatusOK || json.Unmarshal(w.Body.Bytes(), &out) != nil {
			t.Fatalf("exchange failed: %d", w.Code)
		}
		return out["token"]
	}
	google := signIn("google")
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "microsoft", bindingSession: google}, "owner-ms"); err != nil {
		t.Fatal(err)
	}
	ms := signIn("microsoft")

	unauth := httptest.NewRecorder()
	handler.ServeHTTP(unauth, httptest.NewRequest(http.MethodGet, "/v1/vault/key", nil))
	if unauth.Code != http.StatusUnauthorized {
		t.Fatalf("anonymous vault key request got %d", unauth.Code)
	}

	fetchKey := func(token string) string {
		req := httptest.NewRequest(http.MethodGet, "/v1/vault/key", nil)
		req.Header.Set("Authorization", "Bearer "+token)
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, req)
		var out map[string]string
		if w.Code != http.StatusOK || json.Unmarshal(w.Body.Bytes(), &out) != nil {
			t.Fatalf("vault key fetch failed: %d", w.Code)
		}
		return out["key"]
	}
	k1 := fetchKey(google)
	k2 := fetchKey(ms)
	if !isToken(k1) || k1 != k2 {
		t.Fatalf("linked providers received mismatched or invalid vault keys: %q vs %q", k1, k2)
	}
}
