package main

import (
	"context"
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
	"golang.org/x/oauth2"
)

func setupOAuthFixture(t *testing.T, publicSignup bool) (*authService, http.Handler, *rsa.PrivateKey, map[string]struct{ verifier, raw string }) {
	t.Helper()
	db := testDB(t)
	signingKey, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	const clientID = "test-client"
	const issuer = "https://identity.example"
	tokens := make(map[string]struct{ verifier, raw string })
	a := &authService{
		db:           db,
		origin:       "https://novel-sync.example",
		publicSignup: publicSignup,
		providers:    make(map[string]provider),
		attempts:     make(map[string]authAttempt),
		tickets:      make(map[string]loginTicket),
		authLimiter:  newAuthStartLimiter(),
	}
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
			return &http.Response{StatusCode: 400, Body: io.NopCloser(strings.NewReader(`{"error":"invalid_grant"}`))}, nil
		}
		delete(tokens, code)
		body, _ := json.Marshal(map[string]string{"access_token": "fixture", "token_type": "Bearer", "id_token": fixture.raw})
		return &http.Response{
			StatusCode: 200,
			Header:     http.Header{"Content-Type": {"application/json"}},
			Body:       io.NopCloser(strings.NewReader(string(body))),
		}, nil
	})}
	for _, name := range []string{"google", "microsoft"} {
		a.providers[name] = provider{
			config: oauth2.Config{
				ClientID: clientID,
				Endpoint: oauth2.Endpoint{AuthURL: issuer + "/authorize", TokenURL: issuer + "/token", AuthStyle: oauth2.AuthStyleInParams},
			},
			verifier: oidc.NewVerifier(issuer, &oidc.StaticKeySet{PublicKeys: []crypto.PublicKey{&signingKey.PublicKey}}, &oidc.Config{ClientID: clientID}),
		}
	}
	return a, router(a, nil), signingKey, tokens
}

func runOAuthAttempt(
	t *testing.T,
	a *authService,
	handler http.Handler,
	key *rsa.PrivateKey,
	tokens map[string]struct{ verifier, raw string },
	providerName, subject, tenant, binding, expectedAccount string,
	aware, sendCode bool,
) (int, map[string]string) {
	t.Helper()
	proof := randomToken()
	startBody, _ := json.Marshal(map[string]any{
		"provider":  providerName,
		"challenge": digest(proof),
		"link":      binding != "",
	})
	startReq := httptest.NewRequest(http.MethodPost, "/v1/auth/start", strings.NewReader(string(startBody)))
	if binding != "" {
		startReq.Header.Set("Authorization", "Bearer "+binding)
	}
	if aware {
		startReq.Header.Set(accountScopeHeader, "1")
	}
	if expectedAccount != "" {
		startReq.Header.Set(expectedAccountHeader, expectedAccount)
	}
	startRes := httptest.NewRecorder()
	handler.ServeHTTP(startRes, startReq)
	if startRes.Code != http.StatusOK {
		var errBody map[string]string
		_ = json.Unmarshal(startRes.Body.Bytes(), &errBody)
		return startRes.Code, errBody
	}
	var reply map[string]string
	readResponse(t, startRes, http.StatusOK, &reply)
	state := reply["attempt"]
	attempt := a.attempts[state]

	cbPath := "/oauth/" + providerName + "/callback?state=" + url.QueryEscape(state)
	if sendCode {
		code := randomToken()
		claims := map[string]any{
			"iss":   "https://identity.example",
			"aud":   "test-client",
			"sub":   subject,
			"name":  subject,
			"nonce": attempt.nonce,
			"exp":   time.Now().Add(time.Minute).Unix(),
			"iat":   time.Now().Unix(),
			"tid":   tenant,
		}
		tokens[code] = struct{ verifier, raw string }{attempt.verifier, fixtureIDToken(t, key, claims)}
		cbPath += "&code=" + url.QueryEscape(code)
	}
	cbRes := httptest.NewRecorder()
	handler.ServeHTTP(cbRes, httptest.NewRequest(http.MethodGet, cbPath, nil))
	if cbRes.Code != http.StatusOK {
		t.Fatalf("callback status %d", cbRes.Code)
	}

	pollBody, _ := json.Marshal(map[string]string{"attempt": state, "verifier": proof})
	pollRes := httptest.NewRecorder()
	handler.ServeHTTP(pollRes, httptest.NewRequest(http.MethodPost, "/v1/auth/result", strings.NewReader(string(pollBody))))
	var out map[string]string
	_ = json.Unmarshal(pollRes.Body.Bytes(), &out)
	if pollRes.Code != http.StatusOK {
		return pollRes.Code, out
	}

	exBody, _ := json.Marshal(map[string]string{"ticket": out["ticket"], "verifier": proof})
	exReq := httptest.NewRequest(http.MethodPost, "/v1/auth/exchange", strings.NewReader(string(exBody)))
	if aware {
		exReq.Header.Set(accountScopeHeader, "1")
	}
	exRes := httptest.NewRecorder()
	handler.ServeHTTP(exRes, exReq)
	var exOut map[string]string
	_ = json.Unmarshal(exRes.Body.Bytes(), &exOut)
	return exRes.Code, exOut
}

func TestAuthResultStructuredFailCodes(t *testing.T) {
	a, handler, key, tokens := setupOAuthFixture(t, true)

	code, body := runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-corp", "00000000-0000-0000-0000-000000000001", "", "", true, true)
	if code != http.StatusForbidden || body["error"] != "unsupported_tenant" {
		t.Fatalf("expected unsupported_tenant, got %d %v", code, body)
	}

	code, tokA := runOAuthAttempt(t, a, handler, key, tokens, "google", "g-a", consumerTenant, "", "", true, true)
	if code != http.StatusOK || tokA["token"] == "" {
		t.Fatalf("account A login failed: %d %v", code, tokA)
	}
	code, tokB := runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-b", consumerTenant, "", "", true, true)
	if code != http.StatusOK || tokB["token"] == "" {
		t.Fatalf("account B login failed: %d %v", code, tokB)
	}

	// Account A tries to link Microsoft identity already owned by Account B.
	code, body = runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-b", consumerTenant, tokA["token"], "", true, true)
	if code != http.StatusForbidden || body["error"] != "identity_already_linked" {
		t.Fatalf("expected identity_already_linked, got %d %v", code, body)
	}

	// Expected account mismatch.
	sessA, err := a.session(context.Background(), tokA["token"])
	if err != nil {
		t.Fatal(err)
	}
	code, body = runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-b", consumerTenant, "", sessA.accountID, true, true)
	if code != http.StatusForbidden || body["error"] != "account_mismatch" {
		t.Fatalf("expected account_mismatch, got %d %v", code, body)
	}

	// Old client without account scope cannot create a new account.
	code, body = runOAuthAttempt(t, a, handler, key, tokens, "google", "g-legacy-client", consumerTenant, "", "", false, true)
	if code != http.StatusForbidden || body["error"] != "client_update_required" {
		t.Fatalf("expected client_update_required, got %d %v", code, body)
	}

	// Missing code -> oauth_failed.
	code, body = runOAuthAttempt(t, a, handler, key, tokens, "google", "g-err", consumerTenant, "", "", true, false)
	if code != http.StatusForbidden || body["error"] != "oauth_failed" {
		t.Fatalf("expected oauth_failed, got %d %v", code, body)
	}

	// Registration closed.
	aClosed, hClosed, kClosed, tokClosed := setupOAuthFixture(t, false)
	code, body = runOAuthAttempt(t, aClosed, hClosed, kClosed, tokClosed, "google", "g-new", consumerTenant, "", "", true, true)
	if code != http.StatusForbidden || body["error"] != "registration_closed" {
		t.Fatalf("expected registration_closed, got %d %v", code, body)
	}
}

func TestUnlinkIdentity(t *testing.T) {
	a, handler, key, tokens := setupOAuthFixture(t, true)

	code, tokG := runOAuthAttempt(t, a, handler, key, tokens, "google", "g-user", consumerTenant, "", "", true, true)
	if code != http.StatusOK {
		t.Fatalf("signup failed: %d", code)
	}
	tokenG := tokG["token"]

	call := func(method, path, token, body string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(method, path, strings.NewReader(body))
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
			req.Header.Set(accountScopeHeader, "1")
		}
		res := httptest.NewRecorder()
		handler.ServeHTTP(res, req)
		return res
	}

	// Cannot unlink the only identity.
	if res := call(http.MethodPost, "/v1/auth/unlink", tokenG, `{"provider":"google"}`); res.Code != http.StatusConflict || !strings.Contains(res.Body.String(), "last_identity") {
		t.Fatalf("expected 409 last_identity, got %d %s", res.Code, res.Body.String())
	}
	if res := call(http.MethodPost, "/v1/auth/unlink", tokenG, `{"provider":"github"}`); res.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 invalid_provider, got %d", res.Code)
	}

	// Link Microsoft, then log in independently with Microsoft so we have two sessions.
	code, _ = runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-user", consumerTenant, tokenG, "", true, true)
	if code != http.StatusOK {
		t.Fatalf("link microsoft failed: %d", code)
	}
	code, tokM := runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-user", consumerTenant, "", "", true, true)
	if code != http.StatusOK {
		t.Fatalf("login microsoft failed: %d", code)
	}
	tokenM := tokM["token"]

	// Unlink Microsoft while authenticated with Google.
	unlinkMS := call(http.MethodPost, "/v1/auth/unlink", tokenG, `{"provider":"microsoft"}`)
	var p1 profile
	readResponse(t, unlinkMS, http.StatusOK, &p1)
	if p1.Provider != "google" || len(p1.Linked) != 1 || p1.Linked[0] != "google" {
		t.Fatalf("unexpected profile after unlinking microsoft: %+v", p1)
	}
	if res := call(http.MethodGet, "/v1/me", tokenM, ""); res.Code != http.StatusUnauthorized {
		t.Fatalf("expected unlinked microsoft session to be revoked, got %d", res.Code)
	}
	if res := call(http.MethodGet, "/v1/me", tokenG, ""); res.Code != http.StatusOK {
		t.Fatalf("expected google session to remain valid, got %d", res.Code)
	}

	// Re-link Microsoft, then unlink Google using the Google session itself.
	code, tokM2 := runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-user", consumerTenant, tokenG, "", true, true)
	if code != http.StatusOK {
		t.Fatalf("re-link microsoft failed: %d", code)
	}
	unlinkSelf := call(http.MethodPost, "/v1/auth/unlink", tokenG, `{"provider":"google"}`)
	var p2 profile
	readResponse(t, unlinkSelf, http.StatusOK, &p2)
	if p2.Provider != "microsoft" || len(p2.Linked) != 1 || p2.Linked[0] != "microsoft" {
		t.Fatalf("expected active profile provider to switch to remaining microsoft, got %+v", p2)
	}
	if res := call(http.MethodGet, "/v1/me", tokenG, ""); res.Code != http.StatusUnauthorized {
		t.Fatalf("expected unlinked google session to be revoked, got %d", res.Code)
	}
	if res := call(http.MethodGet, "/v1/me", tokM2["token"], ""); res.Code != http.StatusOK {
		t.Fatalf("expected microsoft binding session to remain valid, got %d", res.Code)
	}
}

func TestUnlinkInvalidatesPendingTicketsAcrossRelink(t *testing.T) {
	a, handler, key, tokens := setupOAuthFixture(t, true)

	code, tokG := runOAuthAttempt(t, a, handler, key, tokens, "google", "g-owner", consumerTenant, "", "", true, true)
	if code != http.StatusOK {
		t.Fatalf("signup failed: %d", code)
	}
	tokenG := tokG["token"]

	// Link Microsoft first.
	code, _ = runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-owner", consumerTenant, tokenG, "", true, true)
	if code != http.StatusOK {
		t.Fatalf("initial link failed: %d", code)
	}

	// Obtain a login ticket for Microsoft without exchanging it yet.
	proof := randomToken()
	startBody, _ := json.Marshal(map[string]any{"provider": "microsoft", "challenge": digest(proof)})
	startReq := httptest.NewRequest(http.MethodPost, "/v1/auth/start", strings.NewReader(string(startBody)))
	startReq.Header.Set(accountScopeHeader, "1")
	startRes := httptest.NewRecorder()
	handler.ServeHTTP(startRes, startReq)
	var startOut map[string]string
	readResponse(t, startRes, http.StatusOK, &startOut)
	state := startOut["attempt"]
	attempt := a.attempts[state]

	oauthCode := randomToken()
	claims := map[string]any{
		"iss": "https://identity.example", "aud": "test-client", "sub": "ms-owner", "name": "MS Owner",
		"nonce": attempt.nonce, "exp": time.Now().Add(time.Minute).Unix(), "iat": time.Now().Unix(), "tid": consumerTenant,
	}
	tokens[oauthCode] = struct{ verifier, raw string }{attempt.verifier, fixtureIDToken(t, key, claims)}
	cbRes := httptest.NewRecorder()
	handler.ServeHTTP(cbRes, httptest.NewRequest(http.MethodGet, "/oauth/microsoft/callback?state="+url.QueryEscape(state)+"&code="+url.QueryEscape(oauthCode), nil))
	if cbRes.Code != http.StatusOK {
		t.Fatalf("callback failed: %d", cbRes.Code)
	}
	pollBody, _ := json.Marshal(map[string]string{"attempt": state, "verifier": proof})
	pollRes := httptest.NewRecorder()
	handler.ServeHTTP(pollRes, httptest.NewRequest(http.MethodPost, "/v1/auth/result", strings.NewReader(string(pollBody))))
	var pollOut map[string]string
	readResponse(t, pollRes, http.StatusOK, &pollOut)
	staleTicket := pollOut["ticket"]

	// Unlink Microsoft, then re-link Microsoft (with a different subject).
	unlinkReq := httptest.NewRequest(http.MethodPost, "/v1/auth/unlink", strings.NewReader(`{"provider":"microsoft"}`))
	unlinkReq.Header.Set("Authorization", "Bearer "+tokenG)
	unlinkReq.Header.Set(accountScopeHeader, "1")
	unlinkRes := httptest.NewRecorder()
	handler.ServeHTTP(unlinkRes, unlinkReq)
	if unlinkRes.Code != http.StatusOK {
		t.Fatalf("unlink failed: %d %s", unlinkRes.Code, unlinkRes.Body.String())
	}

	code, _ = runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-other-subject", consumerTenant, tokenG, "", true, true)
	if code != http.StatusOK {
		t.Fatalf("re-link failed: %d", code)
	}

	// Old ticket issued before unlink MUST fail exchange with 403 invalid_ticket.
	exBody, _ := json.Marshal(map[string]string{"ticket": staleTicket, "verifier": proof})
	exReq := httptest.NewRequest(http.MethodPost, "/v1/auth/exchange", strings.NewReader(string(exBody)))
	exReq.Header.Set(accountScopeHeader, "1")
	exRes := httptest.NewRecorder()
	handler.ServeHTTP(exRes, exReq)
	if exRes.Code != http.StatusForbidden || !strings.Contains(exRes.Body.String(), "invalid_ticket") {
		t.Fatalf("expected stale ticket to be rejected with 403 invalid_ticket, got %d %s", exRes.Code, exRes.Body.String())
	}
}

func TestUnlinkRevokesInFlightCallbackAcrossRelink(t *testing.T) {
	a, handler, key, tokens := setupOAuthFixture(t, true)

	code, tokG := runOAuthAttempt(t, a, handler, key, tokens, "google", "g-flight", consumerTenant, "", "", true, true)
	if code != http.StatusOK {
		t.Fatalf("signup failed: %d", code)
	}
	tokenG := tokG["token"]
	sessG, err := a.session(context.Background(), tokenG)
	if err != nil {
		t.Fatal(err)
	}

	code, _ = runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-flight", consumerTenant, tokenG, "", true, true)
	if code != http.StatusOK {
		t.Fatalf("initial link failed: %d", code)
	}

	// Start an OAuth attempt BEFORE unlink (simulating an in-flight callback).
	proof := randomToken()
	startBody, _ := json.Marshal(map[string]any{"provider": "microsoft", "challenge": digest(proof)})
	startReq := httptest.NewRequest(http.MethodPost, "/v1/auth/start", strings.NewReader(string(startBody)))
	startReq.Header.Set(accountScopeHeader, "1")
	startRes := httptest.NewRecorder()
	handler.ServeHTTP(startRes, startReq)
	var startOut map[string]string
	readResponse(t, startRes, http.StatusOK, &startOut)
	inFlightState := startOut["attempt"]

	// Unlink Microsoft while the attempt is still in flight.
	unlinkReq := httptest.NewRequest(http.MethodPost, "/v1/auth/unlink", strings.NewReader(`{"provider":"microsoft"}`))
	unlinkReq.Header.Set("Authorization", "Bearer "+tokenG)
	unlinkReq.Header.Set(accountScopeHeader, "1")
	unlinkRes := httptest.NewRecorder()
	handler.ServeHTTP(unlinkRes, unlinkReq)
	if unlinkRes.Code != http.StatusOK {
		t.Fatalf("unlink failed: %d", unlinkRes.Code)
	}

	// Re-link Microsoft with a new login attempt (which started AFTER unlink and MUST succeed).
	code, _ = runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-flight-new", consumerTenant, tokenG, "", true, true)
	if code != http.StatusOK {
		t.Fatalf("re-link after unlink failed: %d", code)
	}

	// Now the delayed pre-unlink callback completes (calling complete() directly to test authorizeIdentity + UPDATE identity)
	// AND tries to mint a ticket: MUST NOT restore the unlinked identity or overwrite the newly linked identity!
	delayedCode := randomToken()
	delayedAttempt := a.attempts[inFlightState]
	delayedClaims := map[string]any{
		"iss": "https://identity.example", "aud": "test-client", "sub": "ms-flight", "name": "Hijacked Old Name",
		"nonce": delayedAttempt.nonce, "exp": time.Now().Add(time.Minute).Unix(), "iat": time.Now().Unix(), "tid": consumerTenant,
	}
	tokens[delayedCode] = struct{ verifier, raw string }{delayedAttempt.verifier, fixtureIDToken(t, key, delayedClaims)}
	if _, err := a.complete(context.Background(), delayedAttempt, delayedCode); err == nil {
		t.Fatal("expected delayed pre-unlink complete() to reject revoked attempt")
	}

	// Verify DB still has only the re-linked identity and its name was NOT overwritten.
	var dbSub, dbName string
	if err := a.db.QueryRow("SELECT subject, name FROM identity WHERE account_id=? AND provider='microsoft'", sessG.accountID).
		Scan(&dbSub, &dbName); err != nil {
		t.Fatal(err)
	}
	if dbSub != "ms-flight-new" || dbName == "Hijacked Old Name" {
		t.Fatalf("delayed pre-unlink callback corrupted re-linked identity: sub=%q name=%q", dbSub, dbName)
	}

	if delayedTicket := a.finishAttemptWithCode(inFlightState, accountSession{sessG.accountID, "microsoft"}, ""); delayedTicket != "" {
		t.Fatalf("expected delayed pre-unlink callback not to mint ticket, got %q", delayedTicket)
	}
	pollBody, _ := json.Marshal(map[string]string{"attempt": inFlightState, "verifier": proof})
	pollRes := httptest.NewRecorder()
	handler.ServeHTTP(pollRes, httptest.NewRequest(http.MethodPost, "/v1/auth/result", strings.NewReader(string(pollBody))))
	if pollRes.Code != http.StatusForbidden {
		t.Fatalf("expected in-flight pre-unlink attempt to fail with 403, got %d %s", pollRes.Code, pollRes.Body.String())
	}
}

func TestConcurrentCompleteExchangeAndUnlinkNoDeadlock(t *testing.T) {
	a, handler, key, tokens := setupOAuthFixture(t, true)
	a.authLimiter = newIPRateLimiter(rateWindow{limit: 1000, window: time.Minute})
	var tokMu sync.Mutex
	origTransport := a.http.Transport
	a.http = &http.Client{Transport: fixtureTransport(func(r *http.Request) (*http.Response, error) {
		tokMu.Lock()
		defer tokMu.Unlock()
		return origTransport.RoundTrip(r)
	})}

	code, tokG := runOAuthAttempt(t, a, handler, key, tokens, "google", "g-stress", consumerTenant, "", "", true, true)
	if code != http.StatusOK {
		t.Fatalf("signup failed: %d", code)
	}
	tokenG := tokG["token"]
	code, _ = runOAuthAttempt(t, a, handler, key, tokens, "microsoft", "ms-stress", consumerTenant, tokenG, "", true, true)
	if code != http.StatusOK {
		t.Fatalf("link failed: %d", code)
	}

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	var wg sync.WaitGroup
	for i := 0; i < 6; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			for j := 0; j < 5; j++ {
				if ctx.Err() != nil {
					return
				}
				proof := randomToken()
				startBody, _ := json.Marshal(map[string]any{"provider": "microsoft", "challenge": digest(proof)})
				startReq := httptest.NewRequest(http.MethodPost, "/v1/auth/start", strings.NewReader(string(startBody)))
				startReq.Header.Set(accountScopeHeader, "1")
				startRes := httptest.NewRecorder()
				handler.ServeHTTP(startRes, startReq)
				if startRes.Code != http.StatusOK {
					continue
				}
				var startOut map[string]string
				if json.Unmarshal(startRes.Body.Bytes(), &startOut) != nil {
					continue
				}
				state := startOut["attempt"]
				a.mu.Lock()
				att, ok := a.attempts[state]
				a.mu.Unlock()
				if !ok {
					continue
				}
				oauthCode := randomToken()
				claims := map[string]any{
					"iss": "https://identity.example", "aud": "test-client", "sub": "ms-stress", "name": "MS",
					"nonce": att.nonce, "exp": time.Now().Add(time.Minute).Unix(), "iat": time.Now().Unix(), "tid": consumerTenant,
				}
				tokMu.Lock()
				tokens[oauthCode] = struct{ verifier, raw string }{att.verifier, fixtureIDToken(t, key, claims)}
				tokMu.Unlock()

				cbRes := httptest.NewRecorder()
				handler.ServeHTTP(cbRes, httptest.NewRequest(http.MethodGet,
					"/oauth/microsoft/callback?state="+url.QueryEscape(state)+"&code="+url.QueryEscape(oauthCode), nil))

				pollBody, _ := json.Marshal(map[string]string{"attempt": state, "verifier": proof})
				pollRes := httptest.NewRecorder()
				handler.ServeHTTP(pollRes, httptest.NewRequest(http.MethodPost, "/v1/auth/result", strings.NewReader(string(pollBody))))
				if pollRes.Code == http.StatusOK {
					var pollOut map[string]string
					if json.Unmarshal(pollRes.Body.Bytes(), &pollOut) == nil && pollOut["ticket"] != "" {
						exBody, _ := json.Marshal(map[string]string{"ticket": pollOut["ticket"], "verifier": proof})
						exReq := httptest.NewRequest(http.MethodPost, "/v1/auth/exchange", strings.NewReader(string(exBody)))
						exReq.Header.Set(accountScopeHeader, "1")
						exRes := httptest.NewRecorder()
						handler.ServeHTTP(exRes, exReq)
					}
				}
			}
		}(i)
	}

	wg.Add(1)
	go func() {
		defer wg.Done()
		for j := 0; j < 5; j++ {
			unlinkReq := httptest.NewRequest(http.MethodPost, "/v1/auth/unlink", strings.NewReader(`{"provider":"microsoft"}`))
			unlinkReq.Header.Set("Authorization", "Bearer "+tokenG)
			unlinkReq.Header.Set(accountScopeHeader, "1")
			unlinkRes := httptest.NewRecorder()
			handler.ServeHTTP(unlinkRes, unlinkReq)
			time.Sleep(time.Millisecond)
		}
	}()

	done := make(chan struct{})
	go func() {
		wg.Wait()
		close(done)
	}()
	select {
	case <-done:
	case <-ctx.Done():
		t.Fatal("concurrent complete/exchange/unlink timed out (possible deadlock)")
	}
}

func TestExchangeWaitsForIdentityMutation(t *testing.T) {
	db := testDB(t)
	seedLegacyIdentity(t, db, "google", "legacy-google")
	proof, ticket := randomToken(), randomToken()
	a := &authService{
		db: db,
		tickets: map[string]loginTicket{
			ticket: {
				proof: digest(proof), session: accountSession{legacyAccountID, "google"},
				deadline: time.Now().Add(time.Minute),
			},
		},
	}
	body, err := json.Marshal(map[string]string{"ticket": ticket, "verifier": proof})
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan int, 1)
	a.bindMu.Lock()
	go func() {
		r := httptest.NewRequest(http.MethodPost, "/v1/auth/exchange", strings.NewReader(string(body)))
		w := httptest.NewRecorder()
		a.exchange(w, r)
		done <- w.Code
	}()
	select {
	case status := <-done:
		a.bindMu.Unlock()
		t.Fatalf("exchange bypassed identity lock with status %d", status)
	case <-time.After(100 * time.Millisecond):
	}
	a.bindMu.Unlock()
	select {
	case status := <-done:
		if status != http.StatusOK {
			t.Fatalf("exchange returned %d after identity lock released", status)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("exchange did not finish after identity lock released")
	}
}

func TestExpiredCallbackCannotCreateAccount(t *testing.T) {
	a, _, key, tokens := setupOAuthFixture(t, true)
	attempt := authAttempt{
		provider: "google", nonce: randomToken(), verifier: randomToken(), accountAware: true,
		deadline: time.Now().Add(-time.Second),
	}
	code := randomToken()
	token := fixtureIDToken(t, key, map[string]any{
		"iss": "https://identity.example", "aud": "test-client", "sub": "expired-subject", "nonce": attempt.nonce,
		"exp": time.Now().Add(time.Minute).Unix(),
	})
	tokens[code] = struct{ verifier, raw string }{attempt.verifier, token}
	if _, err := a.complete(context.Background(), attempt, code); err == nil {
		t.Fatal("expired callback succeeded")
	}
	var count int
	if err := a.db.QueryRow("SELECT count(*) FROM identity WHERE subject='expired-subject'").Scan(&count); err != nil || count != 0 {
		t.Fatal("expired callback persisted an identity")
	}
}

func TestAttemptsCap512AndCleanupExpired(t *testing.T) {
	a, handler, _, _ := setupOAuthFixture(t, true)
	a.authLimiter = newIPRateLimiter(rateWindow{limit: 1000, window: time.Minute})

	for i := 0; i < 512; i++ {
		body, _ := json.Marshal(map[string]any{"provider": "google", "challenge": digest(randomToken())})
		req := httptest.NewRequest(http.MethodPost, "/v1/auth/start", strings.NewReader(string(body)))
		res := httptest.NewRecorder()
		handler.ServeHTTP(res, req)
		if res.Code != http.StatusOK {
			t.Fatalf("attempt %d failed with %d", i, res.Code)
		}
	}
	body, _ := json.Marshal(map[string]any{"provider": "google", "challenge": digest(randomToken())})
	over := httptest.NewRecorder()
	handler.ServeHTTP(over, httptest.NewRequest(http.MethodPost, "/v1/auth/start", strings.NewReader(string(body))))
	if over.Code != http.StatusTooManyRequests {
		t.Fatalf("expected 513th attempt to fail with 429, got %d", over.Code)
	}

	// Mark an attempt & ticket expired and run background cleanup.
	a.mu.Lock()
	a.attempts["expired-attempt"] = authAttempt{deadline: time.Now().Add(-time.Minute)}
	a.tickets["expired-ticket"] = loginTicket{deadline: time.Now().Add(-time.Minute)}
	a.tickets["active-ticket"] = loginTicket{deadline: time.Now().Add(time.Minute)}
	a.mu.Unlock()

	a.cleanupExpired()

	a.mu.Lock()
	_, hasExpiredAttempt := a.attempts["expired-attempt"]
	_, hasExpiredTicket := a.tickets["expired-ticket"]
	_, hasActiveTicket := a.tickets["active-ticket"]
	a.mu.Unlock()
	if hasExpiredAttempt || hasExpiredTicket || !hasActiveTicket {
		t.Fatalf("cleanupExpired did not prune as expected: expiredAttempt=%v expiredTicket=%v activeTicket=%v",
			hasExpiredAttempt, hasExpiredTicket, hasActiveTicket)
	}
}

func TestClientIPAndAuthStartRateLimit(t *testing.T) {
	req := httptest.NewRequest(http.MethodPost, "/v1/auth/start", nil)
	req.RemoteAddr = "10.0.0.5:4321"
	req.Header.Set("X-Forwarded-For", "203.0.113.9, 172.17.0.2")
	req.Header.Set("X-Real-IP", "198.51.100.2")
	if got := clientIP(req); got != "203.0.113.9" {
		t.Fatalf("expected first XFF hop, got %q", got)
	}

	req.Header.Set("X-Forwarded-For", "not-an-ip")
	if got := clientIP(req); got != "198.51.100.2" {
		t.Fatalf("expected fallback to X-Real-IP, got %q", got)
	}

	req.Header.Del("X-Real-IP")
	if got := clientIP(req); got != "10.0.0.5" {
		t.Fatalf("expected fallback to RemoteAddr, got %q", got)
	}

	a, handler, _, _ := setupOAuthFixture(t, true)
	a.authLimiter = newIPRateLimiter(rateWindow{limit: 2, window: time.Minute})
	start := func(ip string) int {
		body, _ := json.Marshal(map[string]any{"provider": "google", "challenge": digest(randomToken())})
		r := httptest.NewRequest(http.MethodPost, "/v1/auth/start", strings.NewReader(string(body)))
		r.Header.Set("X-Forwarded-For", ip)
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, r)
		return w.Code
	}
	if start("203.0.113.10") != 200 || start("203.0.113.10") != 200 || start("203.0.113.10") != 429 {
		t.Fatal("auth start IP rate limit did not enforce 2/min")
	}
	if start("203.0.113.11") != 200 {
		t.Fatal("different IP should not be rate-limited")
	}
}
