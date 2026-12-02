package main

import (
	"context"
	"crypto"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
	"golang.org/x/oauth2"
)

func TestIndependentOAuthAccountsAndLinkedIdentity(t *testing.T) {
	ctx := context.Background()
	db := testDB(t)
	a := &authService{
		db: db, origin: "https://novel-sync.example", publicSignup: true,
		providers: make(map[string]provider), attempts: make(map[string]authAttempt), tickets: make(map[string]loginTicket),
	}
	signingKey, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	const clientID = "test-client"
	const issuer = "https://identity.example"
	type tokenResponse struct{ verifier, raw string }
	tokens := make(map[string]tokenResponse)
	a.http = &http.Client{Transport: fixtureTransport(func(r *http.Request) (*http.Response, error) {
		if r.URL.Host == "graph.microsoft.com" {
			return &http.Response{StatusCode: 404, Body: http.NoBody}, nil
		}
		if r.URL.Host != "identity.example" || r.URL.Path != "/token" || r.Method != http.MethodPost {
			return nil, io.ErrUnexpectedEOF
		}
		if err := r.ParseForm(); err != nil {
			return nil, err
		}
		code := r.Form.Get("code")
		fixture, ok := tokens[code]
		if !ok || fixture.verifier != r.Form.Get("code_verifier") {
			return nil, io.ErrUnexpectedEOF
		}
		delete(tokens, code)
		body, _ := json.Marshal(map[string]string{"access_token": "fixture", "token_type": "Bearer", "id_token": fixture.raw})
		return &http.Response{StatusCode: 200, Header: http.Header{"Content-Type": {"application/json"}},
			Body: io.NopCloser(strings.NewReader(string(body)))}, nil
	})}
	for _, name := range []string{"google", "microsoft"} {
		a.providers[name] = provider{
			config: oauth2.Config{ClientID: clientID,
				Endpoint: oauth2.Endpoint{AuthURL: issuer + "/authorize", TokenURL: issuer + "/token", AuthStyle: oauth2.AuthStyleInParams}},
			verifier: oidc.NewVerifier(issuer, &oidc.StaticKeySet{PublicKeys: []crypto.PublicKey{&signingKey.PublicKey}}, &oidc.Config{ClientID: clientID}),
		}
	}
	handler := router(a, nil)
	request := func(method, path, token string, aware bool, body any) *httptest.ResponseRecorder {
		t.Helper()
		raw, err := json.Marshal(body)
		if err != nil {
			t.Fatal(err)
		}
		r := httptest.NewRequest(method, path, strings.NewReader(string(raw)))
		if token != "" {
			r.Header.Set("Authorization", "Bearer "+token)
		}
		if aware {
			r.Header.Set(accountScopeHeader, "1")
		}
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, r)
		return w
	}
	login := func(provider, subject, name, binding string, aware bool) string {
		t.Helper()
		proof := randomToken()
		start := request("POST", "/v1/auth/start", binding, aware, map[string]any{
			"provider": provider, "challenge": digest(proof), "link": binding != "",
		})
		var reply map[string]string
		readResponse(t, start, 200, &reply)
		state := reply["attempt"]
		attempt := a.attempts[state]
		code := randomToken()
		claims := map[string]any{
			"iss": issuer, "aud": clientID, "sub": subject, "name": name, "nonce": attempt.nonce,
			"exp": time.Now().Add(time.Minute).Unix(), "iat": time.Now().Unix(),
			"email": "same-email@example.org", "email_verified": true, "tid": consumerTenant,
		}
		tokens[code] = tokenResponse{attempt.verifier, fixtureIDToken(t, signingKey, claims)}
		path := "/oauth/" + provider + "/callback?state=" + url.QueryEscape(state) + "&code=" + url.QueryEscape(code)
		if result := request("GET", path, "", aware, nil); result.Code != 200 {
			t.Fatalf("OAuth callback returned %d", result.Code)
		}
		result := request("POST", "/v1/auth/result", "", aware, map[string]string{"attempt": state, "verifier": proof})
		if result.Code == 403 {
			return ""
		}
		readResponse(t, result, 200, &reply)
		readResponse(t, request("POST", "/v1/auth/exchange", "", aware,
			map[string]string{"ticket": reply["ticket"], "verifier": proof}), 200, &reply)
		return reply["token"]
	}
	googleA := login("google", "google-a", "Reader A", "", true)
	microsoftB := login("microsoft", "microsoft-b", "Reader B", "", true)
	if googleA == "" || microsoftB == "" {
		t.Fatal("independent signup failed")
	}
	if login("microsoft", "microsoft-b", "Reader B", googleA, true) != "" {
		t.Fatal("an identity already attached to another account was linked")
	}
	microsoftA := login("microsoft", "microsoft-a", "Reader A Microsoft", googleA, true)
	if microsoftA == "" {
		t.Fatal("explicit link failed")
	}
	if login("microsoft", "microsoft-a", "Reader A Microsoft", "", false) != "" {
		t.Fatal("account without client-side isolation was allowed into new cloud account")
	}
	if login("google", "google-old-client", "Legacy app", "", false) != "" {
		t.Fatal("old app created a public account")
	}
	microsoftANext := login("microsoft", "microsoft-a", "Reader A Microsoft", "", true)
	if microsoftANext == "" {
		t.Fatal("linked identity could not log in independently")
	}
	var pA, pB, pLinked profile
	readResponse(t, request("GET", "/v1/me", googleA, true, nil), 200, &pA)
	readResponse(t, request("GET", "/v1/me", microsoftB, true, nil), 200, &pB)
	readResponse(t, request("GET", "/v1/me", microsoftANext, true, nil), 200, &pLinked)
	if pA.AccountID == pB.AccountID || pA.AccountID != pLinked.AccountID || len(pA.Profiles) != 2 || len(pB.Profiles) != 1 {
		t.Fatal("incorrect account ownership or profile visibility")
	}
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "microsoft", accountAware: true, expectedAccount: pA.AccountID}, "microsoft-b"); err == nil {
		t.Fatal("a device bound to account A could log in to account B")
	}
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "microsoft", accountAware: true, expectedAccount: pA.AccountID}, "microsoft-c"); err == nil {
		t.Fatal("a bound device could create a new account")
	}
	if request("GET", "/v1/avatar?provider=google", microsoftB, true, nil).Code != 404 {
		t.Fatal("account B can access a provider it has not linked")
	}
	if request("GET", "/v1/vault/key", microsoftB, false, nil).Code != 426 {
		t.Fatal("unsupported client fetched a new account's key")
	}

	keyFor := func(token string) string {
		var result map[string]string
		readResponse(t, request("GET", "/v1/vault/key", token, true, nil), 200, &result)
		if !isToken(result["key"]) {
			t.Fatal("invalid vault key")
		}
		return result["key"]
	}
	keyA, keyB := keyFor(googleA), keyFor(microsoftB)
	if keyA == keyB || keyA != keyFor(microsoftANext) {
		t.Fatal("incorrect key ownership")
	}
	push := func(token, title, progress, key, secret string) {
		t.Helper()
		write := request("POST", "/v1/sync", token, true, pushPayload{Changes: []mutation{
			change("01", "book/sf:20", 0, 10, title),
			change("02", "progress/sf:20", 0, 10, progress),
			change("03", "vault/root", 0, 10, string(fixtureVault(t, key, secret))),
		}})
		readResponse(t, write, 204, nil)
	}
	push(googleA, `{"title":"Reader A"}`, `{"chapterIndex":14}`, keyA, "test-only-api-key-a")
	var empty page
	readResponse(t, request("GET", "/v1/sync?after=0", microsoftB, true, nil), 200, &empty)
	if empty.Head != 0 || len(empty.Changes) != 0 {
		t.Fatal("new account received existing data")
	}
	push(microsoftB, `{"title":"Reader B"}`, `{"chapterIndex":3}`, keyB, "test-only-api-key-b")
	check := func(token, title, progress, key, otherKey, secret string) {
		t.Helper()
		var result page
		readResponse(t, request("GET", "/v1/sync?after=0", token, true, nil), 200, &result)
		if result.Head != 3 || len(result.Changes) != 3 ||
			string(result.Changes[0].Value) != title || string(result.Changes[1].Value) != progress {
			t.Fatal("bookshelf, reading location, or per-account cursor is incorrect")
		}
		var vault record
		readResponse(t, request("GET", "/v1/vault", token, true, nil), 200, &vault)
		if string(vault.Value) != string(result.Changes[2].Value) {
			t.Fatal("vault endpoint returned a different account snapshot")
		}
		if value, err := decryptFixtureVault(t, key, vault.Value); err != nil || value != secret {
			t.Fatal("the account could not recover its own API key")
		}
		if _, err := decryptFixtureVault(t, otherKey, vault.Value); err == nil {
			t.Fatal("another account could decrypt the API key")
		}
	}
	check(microsoftANext, `{"title":"Reader A"}`, `{"chapterIndex":14}`, keyA, keyB, "test-only-api-key-a")
	check(microsoftB, `{"title":"Reader B"}`, `{"chapterIndex":3}`, keyB, keyA, "test-only-api-key-b")
	if _, err := a.session(ctx, microsoftA); err != nil {
		t.Fatal("binding session became invalid")
	}
}

type fixtureTransport func(*http.Request) (*http.Response, error)

func (f fixtureTransport) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func fixtureIDToken(t *testing.T, key *rsa.PrivateKey, claims map[string]any) string {
	t.Helper()
	encode := base64.RawURLEncoding.EncodeToString
	body, err := json.Marshal(claims)
	if err != nil {
		t.Fatal(err)
	}
	unsigned := encode([]byte(`{"alg":"RS256"}`)) + "." + encode(body)
	digest := sha256.Sum256([]byte(unsigned))
	signature, err := rsa.SignPKCS1v15(rand.Reader, key, crypto.SHA256, digest[:])
	if err != nil {
		t.Fatal(err)
	}
	return unsigned + "." + encode(signature)
}

func readResponse(t *testing.T, w *httptest.ResponseRecorder, want int, result any) {
	t.Helper()
	if w.Code != want {
		t.Fatalf("HTTP status %d, want %d", w.Code, want)
	}
	if result != nil {
		if err := json.Unmarshal(w.Body.Bytes(), result); err != nil {
			t.Fatal(err)
		}
	}
}

type fixtureEnvelope struct {
	Version    int    `json:"version"`
	Generation string `json:"generation"`
	Encrypted  struct {
		Nonce      string `json:"nonce"`
		Ciphertext string `json:"ciphertext"`
	} `json:"encrypted"`
}

func fixtureCipher(t *testing.T, key string) cipher.AEAD {
	t.Helper()
	raw, err := base64.RawURLEncoding.DecodeString(key)
	if err != nil {
		t.Fatal(err)
	}
	block, err := aes.NewCipher(raw)
	if err != nil {
		t.Fatal(err)
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		t.Fatal(err)
	}
	return gcm
}

func fixtureVault(t *testing.T, key, secret string) []byte {
	t.Helper()
	gcm := fixtureCipher(t, key)
	nonce := make([]byte, gcm.NonceSize())
	if _, err := rand.Read(nonce); err != nil {
		t.Fatal(err)
	}
	envelope := fixtureEnvelope{Version: 2, Generation: "00000000-0000-0000-0000-000000000001"}
	envelope.Encrypted.Nonce = base64.RawURLEncoding.EncodeToString(nonce)
	aad := []byte("boluomi-vault/2/document/" + envelope.Generation)
	envelope.Encrypted.Ciphertext = base64.RawURLEncoding.EncodeToString(gcm.Seal(nil, nonce, []byte(secret), aad))
	raw, err := json.Marshal(envelope)
	if err != nil {
		t.Fatal(err)
	}
	return raw
}

func decryptFixtureVault(t *testing.T, key string, raw []byte) (string, error) {
	t.Helper()
	var envelope fixtureEnvelope
	if err := json.Unmarshal(raw, &envelope); err != nil {
		return "", err
	}
	nonce, err := base64.RawURLEncoding.DecodeString(envelope.Encrypted.Nonce)
	if err != nil {
		return "", err
	}
	sealed, err := base64.RawURLEncoding.DecodeString(envelope.Encrypted.Ciphertext)
	if err != nil {
		return "", err
	}
	aad := []byte("boluomi-vault/2/document/" + envelope.Generation)
	result, err := fixtureCipher(t, key).Open(nil, nonce, sealed, aad)
	return string(result), err
}

func TestMigrateSingleAccountWithoutChangingRevisionsOrVault(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "legacy.sqlite")
	old, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	defer old.Close()
	_, err = old.Exec(`
		CREATE TABLE identity (provider TEXT PRIMARY KEY, subject TEXT, name TEXT, avatar BLOB);
		CREATE TABLE session (token TEXT PRIMARY KEY, provider TEXT, expires INTEGER);
		CREATE TABLE record (key TEXT PRIMARY KEY, revision INTEGER UNIQUE, stamp INTEGER, value BLOB);
		CREATE TABLE operation (id TEXT PRIMARY KEY, revision INTEGER);
		CREATE TABLE sync_clock (id INTEGER PRIMARY KEY, revision INTEGER);
		CREATE TABLE vault_key (id INTEGER PRIMARY KEY, key TEXT);
		INSERT INTO identity VALUES ('google','legacy-g','Legacy name',NULL), ('microsoft','legacy-ms','Legacy MS',NULL);
		INSERT INTO record VALUES ('book/b', 412, 160, '{"title":"Legacy book"}'), ('progress/b', 413, 161, '{"chapterIndex":42}'),
			('book/deleted', 414, 162, NULL);
		INSERT INTO operation VALUES ('00000000-0000-0000-0000-000000000025', 415);
		INSERT INTO sync_clock VALUES (1,416);`)
	if err != nil {
		t.Fatal(err)
	}
	key, token := randomToken(), randomToken()
	vault := fixtureVault(t, key, "legacy-test-api-key")
	if _, err := old.Exec("INSERT INTO session VALUES(?, 'google', ?)", digest(token), time.Now().Add(time.Hour).Unix()); err != nil {
		t.Fatal(err)
	}
	if _, err := old.Exec("INSERT INTO record VALUES('vault/root',415,163,?)", vault); err != nil {
		t.Fatal(err)
	}
	if _, err := old.Exec("INSERT INTO vault_key VALUES(1,?)", key); err != nil {
		t.Fatal(err)
	}
	if err := old.Close(); err != nil {
		t.Fatal(err)
	}
	for range 2 {
		db, err := openStore(path)
		if err != nil {
			t.Fatal(err)
		}
		defer db.Close()
		a := &authService{db: db, publicSignup: true}
		session, err := a.session(ctx, token)
		if err != nil || session.accountID != legacyAccountID || session.provider != "google" {
			t.Fatal("old session did not survive migration")
		}
		ms, err := a.authorizeIdentity(ctx, authAttempt{provider: "microsoft"}, "legacy-ms")
		if err != nil || ms.accountID != session.accountID {
			t.Fatal("linked identity moved")
		}
		legacy := accountStore{db, session.accountID}
		got, err := legacy.readPage(ctx, 411)
		if err != nil || got.Head != 416 || len(got.Changes) != 4 || got.Changes[2].Value != nil ||
			string(got.Changes[0].Value) != `{"title":"Legacy book"}` || string(got.Changes[1].Value) != `{"chapterIndex":42}` {
			t.Fatal("existing cursor, records, or tombstone changed")
		}
		savedKey, err := legacy.vaultKey(ctx)
		if err != nil || savedKey != key {
			t.Fatal("existing vault key changed")
		}
		if value, err := decryptFixtureVault(t, savedKey, got.Changes[3].Value); err != nil || value != "legacy-test-api-key" {
			t.Fatal("existing API key was not preserved")
		}
		if err := legacy.writeBatch(ctx, pushPayload{Changes: []mutation{change("25", "book/retry", 0, 163, `{"title":"retry"}`)}}); err != nil {
			t.Fatal(err)
		}
		if got, err := legacy.readPage(ctx, 416); err != nil || got.Head != 416 || len(got.Changes) != 0 {
			t.Fatal("an operation already acknowledged before migration ran again")
		}
	}
}
