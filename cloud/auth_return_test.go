package main

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"golang.org/x/oauth2"
)

func TestFirstLoginRequiresConfiguredVerifiedGoogleOwner(t *testing.T) {
	auth := &authService{
		db: testDB(t), ownerGoogleEmail: "owner@gmail.com",
		providers: map[string]provider{
			"google":    {config: oauth2.Config{Endpoint: oauth2.Endpoint{AuthURL: "https://accounts.google.com/oauth"}}},
			"microsoft": {config: oauth2.Config{Endpoint: oauth2.Endpoint{AuthURL: "https://login.microsoftonline.com/authorize"}}},
		},
		attempts: make(map[string]authAttempt),
		tickets:  make(map[string]loginTicket),
	}
	handle := router(auth, nil)
	start := func(provider string) *httptest.ResponseRecorder {
		payload, _ := json.Marshal(map[string]string{
			"provider": provider, "challenge": digest(randomToken()), "enrollment": "legacy-value",
		})
		req := httptest.NewRequest(http.MethodPost, "/v1/auth/start", strings.NewReader(string(payload)))
		result := httptest.NewRecorder()
		handle.ServeHTTP(result, req)
		return result
	}
	if result := start("microsoft"); result.Code != http.StatusPreconditionRequired || len(auth.attempts) != 0 {
		t.Fatalf("unlinked Microsoft sign-in got %d", result.Code)
	}
	if result := start("google"); result.Code != http.StatusOK || len(auth.attempts) != 1 {
		t.Fatalf("Google sign-in start got %d", result.Code)
	}
	google := authAttempt{provider: "google"}
	for _, candidate := range []struct {
		email    string
		verified bool
	}{
		{"another@gmail.com", true},
		{auth.ownerGoogleEmail, false},
	} {
		google.enroll = auth.ownerEnrollmentAllowed(google, candidate.email, candidate.verified)
		if _, err := auth.authorizeIdentity(context.Background(), google, "unauthorized-subject"); err == nil {
			t.Fatal("unapproved Google identity took ownership")
		}
	}
	google.enroll = auth.ownerEnrollmentAllowed(google, "Owner@gmail.com", true)
	if _, err := auth.authorizeIdentity(context.Background(), google, "stable-google-subject"); err != nil {
		t.Fatal(err)
	}
	if _, err := auth.authorizeIdentity(context.Background(), google, "different-google-subject"); err == nil {
		t.Fatal("registered owner was replaced")
	}
}

func TestResumeAuthorizationWithoutOpeningAppLink(t *testing.T) {
	mobileProof, attempt := randomToken(), randomToken()
	auth := &authService{
		db:     testDB(t),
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
	ticket := auth.finishAttempt(attempt, true)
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

	exchange := func(proof string) int {
		return request(http.MethodPost, "/v1/auth/exchange", map[string]string{"ticket": ticket, "verifier": proof}).Code
	}
	if exchange(randomToken()) != http.StatusForbidden || exchange(mobileProof) != http.StatusOK {
		t.Fatal("ticket was not bound to the originating device proof")
	}
	if exchange(mobileProof) != http.StatusForbidden || poll(mobileProof).Code != http.StatusGone {
		t.Fatal("the authorization was usable more than once")
	}
}

func TestMeProfilesAndProviderAvatarSelection(t *testing.T) {
	db := testDB(t)
	ctx := context.Background()
	a := &authService{db: db, tickets: map[string]loginTicket{}}
	if _, err := a.authorizeIdentity(ctx, authAttempt{provider: "google", enroll: true}, "g-sub"); err != nil {
		t.Fatal(err)
	}
	googleAvatar := []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 0}
	msAvatar := []byte{0xff, 0xd8, 0xff, 0xe0, 0, 16, 'J', 'F', 'I', 'F', 0}
	if _, err := db.ExecContext(ctx, "UPDATE identity SET name=?, avatar=? WHERE provider='google'", "Google Nick", googleAvatar); err != nil {
		t.Fatal(err)
	}
	proof, ticket := randomToken(), randomToken()
	a.tickets[ticket] = loginTicket{proof: digest(proof), provider: "google", deadline: time.Now().Add(time.Minute)}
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
