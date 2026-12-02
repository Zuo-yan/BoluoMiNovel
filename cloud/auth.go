package main

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"html/template"
	"io"
	"net/http"
	"net/url"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
	"golang.org/x/oauth2"
)

const consumerTenant = "9188040d-6c67-4c5b-b112-36a304b66dad"

const accountScopeHeader = "X-Boluomi-Account-Scope"
const expectedAccountHeader = "X-Boluomi-Expected-Account"

type accountSession struct {
	accountID string
	provider  string
}

type provider struct {
	config   oauth2.Config
	verifier *oidc.IDTokenVerifier
}

type linkedProfile struct {
	Provider string `json:"provider"`
	Name     string `json:"name"`
	Avatar   bool   `json:"avatar"`
}

type profile struct {
	AccountID string          `json:"accountId"`
	Name      string          `json:"name"`
	Provider  string          `json:"provider"`
	Avatar    bool            `json:"avatar"`
	Linked    []string        `json:"linked"`
	Profiles  []linkedProfile `json:"profiles"`
}

type authAttempt struct {
	provider, proof, nonce, verifier, bindingSession string
	expectedAccount                                  string
	accountAware                                     bool
	epoch                                            uint64
	deadline                                         time.Time
	claimed                                          bool
	failed                                           bool
	failCode                                         string
	ticket                                           string
}

type authError struct {
	code string
	err  error
}

func (e *authError) Error() string {
	if e.err != nil {
		return e.code + ": " + e.err.Error()
	}
	return e.code
}

func (e *authError) Unwrap() error { return e.err }

func authFailCode(err error) string {
	if err == nil {
		return ""
	}
	var ae *authError
	if errors.As(err, &ae) && ae.code != "" {
		return ae.code
	}
	return "oauth_failed"
}

type loginTicket struct {
	proof    string
	token    string
	session  accountSession
	epoch    uint64
	deadline time.Time
	attempt  string
}

type revokeRecord struct {
	epoch uint64
	at    time.Time
}

type authService struct {
	db              *sql.DB
	origin          string
	publicSignup    bool
	providers       map[string]provider
	http            *http.Client
	bindMu          sync.Mutex
	mu              sync.Mutex
	epoch           uint64
	attempts        map[string]authAttempt
	tickets         map[string]loginTicket
	revokedAt       map[string]revokeRecord
	revokedSubjects map[string]revokeRecord
	authLimiter     *ipRateLimiter
	feedback        *feedbackService
}

func revokeKey(accountID, provider string) string {
	return accountID + ":" + provider
}

func newAuth(ctx context.Context, db *sql.DB, origin string) (*authService, error) {
	a := &authService{
		db: db, origin: origin,
		publicSignup: os.Getenv("NOVEL_PUBLIC_SIGNUP") == "true",
		providers:    make(map[string]provider), attempts: make(map[string]authAttempt), tickets: make(map[string]loginTicket),
		revokedAt:       make(map[string]revokeRecord),
		revokedSubjects: make(map[string]revokeRecord),
		http:            &http.Client{Timeout: 8 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }},
		authLimiter:     newAuthStartLimiter(),
	}
	for _, name := range []string{"google", "microsoft"} {
		id := os.Getenv("NOVEL_" + strings.ToUpper(name) + "_ID")
		secret := os.Getenv("NOVEL_" + strings.ToUpper(name) + "_SECRET")
		if id == "" && secret == "" {
			continue
		}
		if id == "" || secret == "" {
			return nil, errors.New("incomplete OAuth configuration")
		}
		issuer := "https://accounts.google.com"
		scopes := []string{"openid", "profile"}
		endpoint := oauth2.Endpoint{}
		var verifier *oidc.IDTokenVerifier
		if name == "microsoft" {
			issuer = "https://login.microsoftonline.com/" + consumerTenant + "/v2.0"
			base := "https://login.microsoftonline.com/consumers/oauth2/v2.0/"
			endpoint = oauth2.Endpoint{AuthURL: base + "authorize", TokenURL: base + "token", AuthStyle: oauth2.AuthStyleInParams}
			keys := oidc.NewRemoteKeySet(oidc.ClientContext(context.Background(), a.http), "https://login.microsoftonline.com/consumers/discovery/v2.0/keys")
			verifier = oidc.NewVerifier(issuer, keys, &oidc.Config{ClientID: id})
			scopes = append(scopes, "https://graph.microsoft.com/User.Read")
		} else {
			google, err := oidc.NewProvider(oidc.ClientContext(ctx, a.http), issuer)
			if err != nil {
				return nil, err
			}
			endpoint = google.Endpoint()
			verifier = google.Verifier(&oidc.Config{ClientID: id})
		}
		a.providers[name] = provider{
			config:   oauth2.Config{ClientID: id, ClientSecret: secret, RedirectURL: origin + "/oauth/" + name + "/callback", Endpoint: endpoint, Scopes: scopes},
			verifier: verifier,
		}
	}
	return a, nil
}

func randomToken() string {
	var raw [32]byte
	if _, err := rand.Read(raw[:]); err != nil {
		panic(err)
	}
	return base64.RawURLEncoding.EncodeToString(raw[:])
}

func digest(token string) string {
	hash := sha256.Sum256([]byte(token))
	return base64.RawURLEncoding.EncodeToString(hash[:])
}

func isToken(token string) bool {
	data, err := base64.RawURLEncoding.DecodeString(token)
	return err == nil && len(data) == 32
}

func (a *authService) session(ctx context.Context, secret string) (accountSession, error) {
	return lookupSession(ctx, a.db, secret)
}

type sessionQuerier interface {
	QueryRowContext(context.Context, string, ...any) *sql.Row
}

func lookupSession(ctx context.Context, q sessionQuerier, secret string) (accountSession, error) {
	if !isToken(secret) {
		return accountSession{}, sql.ErrNoRows
	}
	var session accountSession
	err := q.QueryRowContext(ctx, "SELECT account_id,provider FROM session WHERE token=? AND expires>?", digest(secret), time.Now().Unix()).
		Scan(&session.accountID, &session.provider)
	return session, err
}

func accountAware(r *http.Request) bool {
	return r.Header.Get(accountScopeHeader) == "1"
}

func bearer(r *http.Request) string {
	token, _ := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	return token
}

func (a *authService) start(w http.ResponseWriter, r *http.Request) {
	if a.authLimiter != nil && !a.authLimiter.allow(clientIP(r)) {
		fail(w, http.StatusTooManyRequests, "rate_limited")
		return
	}
	var input struct {
		Provider   string `json:"provider"`
		Challenge  string `json:"challenge"`
		Enrollment string `json:"enrollment"` // Accepted for compatibility with Android 1.0.2 and earlier.
		Link       bool   `json:"link"`
	}
	if !decode(w, r, &input, 4096) {
		return
	}
	idp, ok := a.providers[input.Provider]
	if !ok || !isToken(input.Challenge) {
		fail(w, 400, "provider_unavailable")
		return
	}
	attempt := authAttempt{provider: input.Provider, proof: input.Challenge, nonce: randomToken(),
		verifier: oauth2.GenerateVerifier(), deadline: time.Now().Add(5 * time.Minute),
		accountAware: accountAware(r), expectedAccount: r.Header.Get(expectedAccountHeader)}
	if id := attempt.expectedAccount; id != "" && id != legacyAccountID && !isToken(id) {
		fail(w, 400, "invalid_request")
		return
	}
	if input.Link {
		session, err := a.session(r.Context(), bearer(r))
		if err != nil {
			fail(w, 401, "session_required")
			return
		}
		if session.accountID != legacyAccountID && !attempt.accountAware {
			fail(w, 426, "client_update_required")
			return
		}
		if attempt.expectedAccount != "" && attempt.expectedAccount != session.accountID {
			fail(w, 403, "account_mismatch")
			return
		}
		attempt.bindingSession = bearer(r)
	}
	state := randomToken()
	a.mu.Lock()
	a.cleanupExpiredLocked(time.Now())
	if len(a.attempts) >= 512 {
		a.mu.Unlock()
		fail(w, 429, "try_later")
		return
	}
	attempt.epoch = a.epoch
	a.attempts[state] = attempt
	a.mu.Unlock()
	location := idp.config.AuthCodeURL(state, oauth2.S256ChallengeOption(attempt.verifier),
		oidc.Nonce(attempt.nonce), oauth2.SetAuthURLParam("prompt", "select_account"))
	send(w, 200, map[string]string{"url": location, "attempt": state})
}

func (a *authService) cleanupExpired() {
	a.mu.Lock()
	a.cleanupExpiredLocked(time.Now())
	a.mu.Unlock()
	if a.authLimiter != nil {
		a.authLimiter.cleanup()
	}
	if a.feedback != nil && a.feedback.limiter != nil {
		a.feedback.limiter.cleanup()
	}
}

func (a *authService) cleanupExpiredLocked(now time.Time) {
	for key, value := range a.attempts {
		if now.After(value.deadline) {
			delete(a.attempts, key)
		}
	}
	for key, value := range a.tickets {
		if now.After(value.deadline) {
			delete(a.tickets, key)
		}
	}
	for key, rec := range a.revokedAt {
		if now.Sub(rec.at) > 10*time.Minute {
			delete(a.revokedAt, key)
		}
	}
	for key, rec := range a.revokedSubjects {
		if now.Sub(rec.at) > 10*time.Minute {
			delete(a.revokedSubjects, key)
		}
	}
}

type authReturn struct {
	Success bool
	Link    template.URL
}

var returnPage = template.Must(template.New("return").Parse(`<!doctype html><html lang="zh-CN">
<meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>菠萝蜜小说</title><main>{{if .Success}}<p>已完成身份验证。</p>
{{if .Link}}<p><a href="{{.Link}}">回到菠萝蜜小说</a></p>{{end}}
<p>如果没有自动打开，请手动切回菠萝蜜小说，App 会继续核对登录结果。</p>
{{else}}<p>登录未完成，请回到菠萝蜜小说重试。</p>{{end}}</main></html>`))

func (a *authService) renderReturn(w http.ResponseWriter, r *http.Request, ticket string, showLink bool) {
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	page := authReturn{Success: ticket != ""}
	if showLink && page.Success {
		target := a.origin + "/app/auth?ticket=" + url.QueryEscape(ticket)
		agent := r.UserAgent()
		if strings.Contains(agent, "Android") && strings.Contains(agent, "Chrome/") {
			target = "intent://" + strings.TrimPrefix(target, "https://") +
				"#Intent;scheme=https;package=com.novelai.assistant;S.browser_fallback_url=" + url.QueryEscape(target) + ";end"
		}
		// The authority comes from the configured HTTPS origin.
		page.Link = template.URL(target)
	}
	returnPage.Execute(w, page)
}

func (a *authService) callback(w http.ResponseWriter, r *http.Request) {
	query := r.URL.Query()
	state := query.Get("state")
	a.mu.Lock()
	attempt, found := a.attempts[state]
	if !found || !time.Now().Before(attempt.deadline) || attempt.provider != r.PathValue("provider") {
		a.mu.Unlock()
		a.renderReturn(w, r, "", false)
		return
	}
	if attempt.claimed {
		a.mu.Unlock()
		a.renderReturn(w, r, attempt.ticket, true)
		return
	}
	attempt.claimed = true
	// The callback must authorize within the original deadline. Keep its polling state
	// briefly while the database commit and the handoff of that outcome finish.
	inFlight := attempt
	inFlight.deadline = attempt.deadline.Add(30 * time.Second)
	a.attempts[state] = inFlight
	a.mu.Unlock()
	var session accountSession
	failCode := ""
	if code := query.Get("code"); code != "" {
		var err error
		session, err = a.complete(r.Context(), attempt, code)
		if err != nil {
			failCode = authFailCode(err)
		}
	} else {
		failCode = "oauth_failed"
	}
	ticket := a.finishAttemptWithCode(state, session, failCode)
	a.renderReturn(w, r, ticket, true)
}

func (a *authService) finishAttempt(id string, session accountSession) string {
	failCode := ""
	if session.accountID == "" {
		failCode = "oauth_failed"
	}
	return a.finishAttemptWithCode(id, session, failCode)
}

func (a *authService) finishAttemptWithCode(id string, session accountSession, failCode string) string {
	a.mu.Lock()
	defer a.mu.Unlock()
	attempt, exists := a.attempts[id]
	if !exists || !time.Now().Before(attempt.deadline) {
		return ""
	}
	attempt.nonce, attempt.verifier, attempt.bindingSession = "", "", ""
	if session.accountID != "" {
		if rev, ok := a.revokedAt[revokeKey(session.accountID, session.provider)]; ok && attempt.epoch < rev.epoch {
			session = accountSession{}
			failCode = "oauth_failed"
		}
	}
	success := session.accountID != ""
	attempt.failed = !success
	if success {
		attempt.failCode = ""
		attempt.ticket = randomToken()
		attempt.deadline = time.Now().Add(3 * time.Minute)
		a.tickets[attempt.ticket] = loginTicket{
			proof: attempt.proof, session: session, epoch: attempt.epoch, deadline: attempt.deadline, attempt: id,
		}
	} else {
		if failCode == "" {
			failCode = "oauth_failed"
		}
		attempt.failCode = failCode
	}
	a.attempts[id] = attempt
	return attempt.ticket
}

func (a *authService) authResult(w http.ResponseWriter, r *http.Request) {
	var input struct {
		Attempt  string `json:"attempt"`
		Verifier string `json:"verifier"`
	}
	if !decode(w, r, &input, 4096) {
		return
	}
	if !isToken(input.Attempt) || !isToken(input.Verifier) {
		fail(w, 400, "invalid_request")
		return
	}
	a.mu.Lock()
	attempt, found := a.attempts[input.Attempt]
	a.mu.Unlock()
	if !found || !time.Now().Before(attempt.deadline) {
		fail(w, 410, "attempt_expired")
		return
	}
	if subtle.ConstantTimeCompare([]byte(digest(input.Verifier)), []byte(attempt.proof)) != 1 {
		fail(w, 403, "authorization_unavailable")
		return
	}
	if attempt.failed {
		code := attempt.failCode
		if code == "" {
			code = "oauth_failed"
		}
		fail(w, 403, code)
		return
	}
	if attempt.ticket == "" {
		send(w, 202, map[string]string{"status": "pending"})
		return
	}
	send(w, 200, map[string]string{"status": "ready", "ticket": attempt.ticket})
}

func (a *authService) appFallback(w http.ResponseWriter, r *http.Request) {
	key := r.URL.Query().Get("ticket")
	a.mu.Lock()
	ticket, found := a.tickets[key]
	a.mu.Unlock()
	if !found || !time.Now().Before(ticket.deadline) {
		key = ""
	}
	a.renderReturn(w, r, key, false)
}

func (a *authService) complete(ctx context.Context, attempt authAttempt, code string) (accountSession, error) {
	ctx, cancel := context.WithDeadline(ctx, attempt.deadline)
	defer cancel()

	idp := a.providers[attempt.provider]
	ctx = oidc.ClientContext(ctx, a.http)
	token, err := idp.config.Exchange(ctx, code, oauth2.VerifierOption(attempt.verifier))
	if err != nil {
		return accountSession{}, &authError{code: "oauth_failed", err: err}
	}
	raw, _ := token.Extra("id_token").(string)
	identity, err := idp.verifier.Verify(ctx, raw)
	if err != nil {
		return accountSession{}, &authError{code: "oauth_failed", err: err}
	}
	if identity.Nonce != attempt.nonce || identity.Subject == "" {
		return accountSession{}, &authError{code: "oauth_failed", err: errors.New("invalid identity")}
	}
	var details struct {
		Name    string `json:"name"`
		Picture string `json:"picture"`
		Tenant  string `json:"tid"`
	}
	if err := identity.Claims(&details); err != nil {
		return accountSession{}, &authError{code: "oauth_failed", err: err}
	}
	if attempt.provider == "microsoft" && details.Tenant != consumerTenant {
		return accountSession{}, &authError{code: "unsupported_tenant", err: errors.New("unexpected tenant")}
	}
	// Fetch avatar over HTTP before acquiring bindMu so bindMu only guards local DB writes.
	avatar := a.avatar(ctx, attempt.provider, details.Picture, token.AccessToken)
	name := strings.TrimSpace(details.Name)
	if name == "" {
		if attempt.provider == "microsoft" {
			name = "Microsoft 用户"
		} else {
			name = "Google 用户"
		}
	}
	if chars := []rune(name); len(chars) > 100 {
		name = string(chars[:100])
	}

	a.bindMu.Lock()
	defer a.bindMu.Unlock()

	if err := ctx.Err(); err != nil {
		return accountSession{}, &authError{code: "oauth_failed", err: err}
	}
	session, err := a.authorizeIdentity(ctx, attempt, identity.Subject)
	if err != nil {
		return accountSession{}, err
	}
	_, err = a.db.ExecContext(ctx, `UPDATE identity SET name=?,avatar=COALESCE(?,avatar) WHERE account_id=? AND provider=?`,
		name, avatar, session.accountID, session.provider)
	if err != nil {
		return accountSession{}, &authError{code: "oauth_failed", err: err}
	}
	return session, nil
}

type revocationSnapshot struct {
	accounts map[string]uint64
	subjects map[string]uint64
}

func (a *authService) snapshotRevocations() revocationSnapshot {
	a.mu.Lock()
	defer a.mu.Unlock()
	accounts := make(map[string]uint64, len(a.revokedAt))
	for k, v := range a.revokedAt {
		accounts[k] = v.epoch
	}
	subjects := make(map[string]uint64, len(a.revokedSubjects))
	for k, v := range a.revokedSubjects {
		subjects[k] = v.epoch
	}
	return revocationSnapshot{accounts: accounts, subjects: subjects}
}

func (s revocationSnapshot) isRevoked(accountID, providerName, subject string, attemptEpoch uint64) bool {
	if accountID != "" {
		if ep, ok := s.accounts[revokeKey(accountID, providerName)]; ok && attemptEpoch < ep {
			return true
		}
	}
	if subject != "" {
		if ep, ok := s.subjects[revokeKey(providerName, subject)]; ok && attemptEpoch < ep {
			return true
		}
	}
	return false
}

// This is reached only after verifying the provider's ID token and nonce.
func (a *authService) authorizeIdentity(ctx context.Context, attempt authAttempt, subject string) (accountSession, error) {
	// Snapshot revocations before opening the SQLite transaction so a.mu and the single SQLite connection never nest.
	rev := a.snapshotRevocations()
	var session accountSession
	tx, err := a.db.BeginTx(ctx, nil)
	if err != nil {
		return session, &authError{code: "oauth_failed", err: err}
	}
	defer tx.Rollback()
	target := attempt.expectedAccount
	if attempt.bindingSession != "" {
		binding, err := lookupSession(ctx, tx, attempt.bindingSession)
		if err != nil {
			return session, &authError{code: "oauth_failed", err: errors.New("invalid binding session")}
		}
		if target != "" && binding.accountID != target {
			return session, &authError{code: "account_mismatch", err: errors.New("invalid binding session")}
		}
		target = binding.accountID
	}
	if rev.isRevoked(target, attempt.provider, subject, attempt.epoch) {
		return session, &authError{code: "oauth_failed", err: errors.New("authorization revoked")}
	}
	var id string
	err = tx.QueryRowContext(ctx, "SELECT account_id FROM identity WHERE provider=? AND subject=?", attempt.provider, subject).Scan(&id)
	if err == nil {
		if rev.isRevoked(id, attempt.provider, subject, attempt.epoch) {
			return session, &authError{code: "oauth_failed", err: errors.New("authorization revoked")}
		}
		if !attempt.accountAware && id != legacyAccountID {
			return session, &authError{code: "client_update_required", err: errors.New("client update required")}
		}
		if target != "" && target != id {
			if attempt.bindingSession != "" {
				return session, &authError{code: "identity_already_linked", err: errors.New("identity belongs to another account")}
			}
			return session, &authError{code: "account_mismatch", err: errors.New("identity belongs to another account")}
		}
		return accountSession{id, attempt.provider}, nil
	}
	if err != sql.ErrNoRows {
		return session, &authError{code: "oauth_failed", err: err}
	}
	if attempt.bindingSession == "" {
		if target != "" {
			return session, &authError{code: "account_mismatch", err: errors.New("registration unavailable for this sign-in")}
		}
		if !attempt.accountAware {
			return session, &authError{code: "client_update_required", err: errors.New("client update required")}
		}
		if !a.publicSignup {
			return session, &authError{code: "registration_closed", err: errors.New("registration unavailable for this sign-in")}
		}
		id = randomToken()
		if _, err := tx.ExecContext(ctx, "INSERT INTO account VALUES(?)", id); err != nil {
			return session, &authError{code: "oauth_failed", err: err}
		}
		if _, err := tx.ExecContext(ctx, "INSERT INTO sync_clock VALUES(?,0)", id); err != nil {
			return session, &authError{code: "oauth_failed", err: err}
		}
	} else {
		id = target
		if rev.isRevoked(id, attempt.provider, subject, attempt.epoch) {
			return session, &authError{code: "oauth_failed", err: errors.New("authorization revoked")}
		}
		if !attempt.accountAware && id != legacyAccountID {
			return session, &authError{code: "client_update_required", err: errors.New("client update required")}
		}
		var existingSubject string
		err := tx.QueryRowContext(ctx, "SELECT subject FROM identity WHERE account_id=? AND provider=?", id, attempt.provider).Scan(&existingSubject)
		if err == nil {
			return session, &authError{code: "identity_already_linked", err: errors.New("provider already linked to this account")}
		}
		if err != sql.ErrNoRows {
			return session, &authError{code: "oauth_failed", err: err}
		}
	}
	defaultName := "Google 用户"
	if attempt.provider == "microsoft" {
		defaultName = "Microsoft 用户"
	}
	if _, err := tx.ExecContext(ctx, "INSERT INTO identity(account_id,provider,subject,name) VALUES(?,?,?,?)",
		id, attempt.provider, subject, defaultName); err != nil {
		return session, &authError{code: "oauth_failed", err: err}
	}
	if err := tx.Commit(); err != nil {
		return session, &authError{code: "oauth_failed", err: err}
	}
	return accountSession{id, attempt.provider}, nil
}

func (a *authService) avatar(ctx context.Context, name, picture, access string) []byte {
	if name == "microsoft" {
		picture = "https://graph.microsoft.com/v1.0/me/photo/$value"
	}
	u, err := url.Parse(picture)
	if err != nil || u.Scheme != "https" || u.User != nil || u.Port() != "" {
		return nil
	}
	if name == "google" && !strings.HasSuffix(u.Hostname(), ".googleusercontent.com") {
		return nil
	}
	req, err := http.NewRequestWithContext(ctx, "GET", u.String(), nil)
	if err != nil {
		return nil
	}
	if name == "microsoft" {
		req.Header.Set("Authorization", "Bearer "+access)
	}
	res, err := a.http.Do(req)
	if err != nil {
		return nil
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return nil
	}
	raw, err := io.ReadAll(io.LimitReader(res.Body, 512<<10+1))
	if err != nil || len(raw) > 512<<10 {
		return nil
	}
	switch http.DetectContentType(raw) {
	case "image/jpeg", "image/png", "image/webp":
		return raw
	}
	return nil
}

func (a *authService) exchange(w http.ResponseWriter, r *http.Request) {
	var input struct {
		Ticket   string `json:"ticket"`
		Verifier string `json:"verifier"`
	}
	if !decode(w, r, &input, 4096) {
		return
	}
	a.bindMu.Lock()
	defer a.bindMu.Unlock()

	a.mu.Lock()
	ticket, found := a.tickets[input.Ticket]
	rev, revoked := a.revokedAt[revokeKey(ticket.session.accountID, ticket.session.provider)]
	if !found || time.Now().After(ticket.deadline) || (revoked && ticket.epoch < rev.epoch) || !isToken(input.Verifier) ||
		subtle.ConstantTimeCompare([]byte(digest(input.Verifier)), []byte(ticket.proof)) != 1 {
		a.mu.Unlock()
		fail(w, 403, "invalid_ticket")
		return
	}
	if ticket.session.accountID != legacyAccountID && !accountAware(r) {
		a.mu.Unlock()
		fail(w, 426, "client_update_required")
		return
	}
	a.mu.Unlock()

	if ticket.token != "" {
		send(w, 200, map[string]string{"token": ticket.token})
		return
	}
	secret := randomToken()
	if _, err := a.db.ExecContext(r.Context(), "INSERT INTO session VALUES(?,?,?,?)",
		digest(secret), ticket.session.accountID, ticket.session.provider, time.Now().Add(30*24*time.Hour).Unix()); err != nil {
		fail(w, 500, "server_error")
		return
	}
	// Recover the same session if the device lost the response. The original proof and deadline still apply.
	a.mu.Lock()
	if current, exists := a.tickets[input.Ticket]; exists {
		current.token = secret
		a.tickets[input.Ticket] = current
	}
	a.mu.Unlock()
	send(w, 200, map[string]string{"token": secret})
}

type profileQuerier interface {
	QueryRowContext(context.Context, string, ...any) *sql.Row
	QueryContext(context.Context, string, ...any) (*sql.Rows, error)
}

func loadProfile(ctx context.Context, q profileQuerier, accountID, activeProvider string) (profile, error) {
	result := profile{
		AccountID: accountID,
		Provider:  activeProvider,
		Linked:    []string{},
		Profiles:  []linkedProfile{},
	}
	if err := q.QueryRowContext(ctx, "SELECT name,avatar IS NOT NULL FROM identity WHERE account_id=? AND provider=?",
		accountID, activeProvider).
		Scan(&result.Name, &result.Avatar); err != nil {
		return profile{}, err
	}
	rows, err := q.QueryContext(ctx, "SELECT provider, name, avatar IS NOT NULL FROM identity WHERE account_id=? ORDER BY provider", accountID)
	if err != nil {
		return profile{}, err
	}
	defer rows.Close()
	for rows.Next() {
		var item linkedProfile
		if err := rows.Scan(&item.Provider, &item.Name, &item.Avatar); err != nil {
			return profile{}, err
		}
		result.Linked = append(result.Linked, item.Provider)
		result.Profiles = append(result.Profiles, item)
	}
	if err := rows.Err(); err != nil {
		return profile{}, err
	}
	return result, nil
}

func (a *authService) me(w http.ResponseWriter, r *http.Request, session accountSession) {
	result, err := loadProfile(r.Context(), a.db, session.accountID, session.provider)
	if err != nil {
		fail(w, 500, "server_error")
		return
	}
	send(w, 200, result)
}

func (a *authService) unlink(w http.ResponseWriter, r *http.Request, session accountSession) {
	var input struct {
		Provider string `json:"provider"`
	}
	if !decode(w, r, &input, 4096) {
		return
	}
	if input.Provider != "google" && input.Provider != "microsoft" {
		fail(w, 400, "invalid_provider")
		return
	}
	a.bindMu.Lock()
	defer a.bindMu.Unlock()

	tx, err := a.db.BeginTx(r.Context(), nil)
	if err != nil {
		fail(w, 500, "server_error")
		return
	}
	defer tx.Rollback()

	if _, err := lookupSession(r.Context(), tx, bearer(r)); err != nil {
		fail(w, http.StatusUnauthorized, "session_required")
		return
	}

	var count int
	if err := tx.QueryRowContext(r.Context(), "SELECT COUNT(*) FROM identity WHERE account_id=?", session.accountID).Scan(&count); err != nil {
		fail(w, 500, "server_error")
		return
	}
	if count < 2 {
		fail(w, 409, "last_identity")
		return
	}

	var unlinkedSubject string
	err = tx.QueryRowContext(r.Context(), "SELECT subject FROM identity WHERE account_id=? AND provider=?",
		session.accountID, input.Provider).Scan(&unlinkedSubject)
	if errors.Is(err, sql.ErrNoRows) {
		fail(w, 404, "identity_not_found")
		return
	}
	if err != nil {
		fail(w, 500, "server_error")
		return
	}

	if _, err := tx.ExecContext(r.Context(), "DELETE FROM session WHERE account_id=? AND provider=?",
		session.accountID, input.Provider); err != nil {
		fail(w, 500, "server_error")
		return
	}
	res, err := tx.ExecContext(r.Context(), "DELETE FROM identity WHERE account_id=? AND provider=?",
		session.accountID, input.Provider)
	if err != nil {
		fail(w, 500, "server_error")
		return
	}
	if rows, err := res.RowsAffected(); err != nil || rows == 0 {
		fail(w, 404, "identity_not_found")
		return
	}

	displayProvider := session.provider
	if displayProvider == input.Provider {
		if err := tx.QueryRowContext(r.Context(), "SELECT provider FROM identity WHERE account_id=? ORDER BY provider LIMIT 1",
			session.accountID).Scan(&displayProvider); err != nil {
			fail(w, 500, "server_error")
			return
		}
	}

	result, err := loadProfile(r.Context(), tx, session.accountID, displayProvider)
	if err != nil {
		fail(w, 500, "server_error")
		return
	}
	if err := tx.Commit(); err != nil {
		fail(w, 500, "server_error")
		return
	}
	a.mu.Lock()
	a.epoch++
	now := time.Now()
	if a.revokedAt == nil {
		a.revokedAt = make(map[string]revokeRecord)
	}
	if a.revokedSubjects == nil {
		a.revokedSubjects = make(map[string]revokeRecord)
	}
	a.revokedAt[revokeKey(session.accountID, input.Provider)] = revokeRecord{epoch: a.epoch, at: now}
	if unlinkedSubject != "" {
		a.revokedSubjects[revokeKey(input.Provider, unlinkedSubject)] = revokeRecord{epoch: a.epoch, at: now}
	}
	for tKey, ticket := range a.tickets {
		if ticket.session.accountID == session.accountID && ticket.session.provider == input.Provider {
			delete(a.tickets, tKey)
			if ticket.attempt != "" {
				delete(a.attempts, ticket.attempt)
			}
		}
	}
	for aKey, att := range a.attempts {
		if att.provider == input.Provider && att.expectedAccount == session.accountID {
			delete(a.attempts, aKey)
		}
	}
	a.mu.Unlock()
	send(w, 200, result)
}

func (a *authService) photo(w http.ResponseWriter, r *http.Request, session accountSession) {
	provider := session.provider
	if target := r.URL.Query().Get("provider"); target != "" {
		if target != "google" && target != "microsoft" {
			fail(w, 400, "invalid_provider")
			return
		}
		provider = target
	}
	var photo []byte
	if err := a.db.QueryRowContext(r.Context(), "SELECT avatar FROM identity WHERE account_id=? AND provider=?",
		session.accountID, provider).Scan(&photo); err != nil || len(photo) == 0 {
		fail(w, 404, "no_avatar")
		return
	}
	w.Header().Set("Content-Type", http.DetectContentType(photo))
	w.Write(photo)
}

func (a *authService) logout(w http.ResponseWriter, r *http.Request, _ accountSession) {
	if _, err := a.db.ExecContext(r.Context(), "DELETE FROM session WHERE token=?", digest(bearer(r))); err != nil {
		fail(w, 500, "server_error")
		return
	}
	w.WriteHeader(204)
}

func (a *authService) required(handler func(http.ResponseWriter, *http.Request, accountSession)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		session, err := a.session(r.Context(), bearer(r))
		if err != nil {
			fail(w, 401, "session_required")
			return
		}
		if session.accountID != legacyAccountID && !accountAware(r) {
			fail(w, 426, "client_update_required")
			return
		}
		handler(w, r, session)
	}
}

func decode(w http.ResponseWriter, r *http.Request, to any, limit int64) bool {
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, limit))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(to); err != nil || decoder.Decode(new(any)) != io.EOF {
		fail(w, 400, "invalid_request")
		return false
	}
	return true
}
