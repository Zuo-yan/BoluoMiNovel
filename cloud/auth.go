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
	"net/mail"
	"net/url"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
	"golang.org/x/oauth2"
)

const consumerTenant = "9188040d-6c67-4c5b-b112-36a304b66dad"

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
	Name     string          `json:"name"`
	Provider string          `json:"provider"`
	Avatar   bool            `json:"avatar"`
	Linked   []string        `json:"linked"`
	Profiles []linkedProfile `json:"profiles"`
}

type authAttempt struct {
	provider, proof, nonce, verifier, bindingSession string
	enroll                                           bool
	deadline                                         time.Time
	claimed                                          bool
	failed                                           bool
	ticket                                           string
}

type loginTicket struct {
	proof, provider string
	deadline        time.Time
	attempt         string
}

type authService struct {
	db               *sql.DB
	origin           string
	ownerGoogleEmail string
	providers        map[string]provider
	http             *http.Client
	mu               sync.Mutex
	attempts         map[string]authAttempt
	tickets          map[string]loginTicket
}

func newAuth(ctx context.Context, db *sql.DB, origin string) (*authService, error) {
	a := &authService{
		db: db, origin: origin,
		ownerGoogleEmail: strings.ToLower(strings.TrimSpace(os.Getenv("NOVEL_OWNER_GOOGLE_EMAIL"))),
		providers:        make(map[string]provider), attempts: make(map[string]authAttempt), tickets: make(map[string]loginTicket),
		http: &http.Client{Timeout: 8 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }},
	}
	if a.ownerGoogleEmail != "" {
		address, err := mail.ParseAddress(a.ownerGoogleEmail)
		if err != nil || address.Address != a.ownerGoogleEmail || !strings.HasSuffix(address.Address, "@gmail.com") {
			return nil, errors.New("configured owner must be a Gmail address")
		}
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
			if a.ownerGoogleEmail != "" {
				scopes = append(scopes, "email")
			}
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

func (a *authService) session(ctx context.Context, secret string) (string, error) {
	if !isToken(secret) {
		return "", sql.ErrNoRows
	}
	var provider string
	err := a.db.QueryRowContext(ctx, "SELECT provider FROM session WHERE token=? AND expires>?", digest(secret), time.Now().Unix()).Scan(&provider)
	return provider, err
}

func bearer(r *http.Request) string {
	token, _ := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	return token
}

func (a *authService) start(w http.ResponseWriter, r *http.Request) {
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
		verifier: oauth2.GenerateVerifier(), deadline: time.Now().Add(5 * time.Minute)}
	if input.Link {
		if _, err := a.session(r.Context(), bearer(r)); err != nil {
			fail(w, 401, "session_required")
			return
		}
		attempt.bindingSession = bearer(r)
	} else if a.ownerGoogleEmail == "" || input.Provider != "google" {
		var linked bool
		err := a.db.QueryRowContext(r.Context(),
			"SELECT EXISTS(SELECT 1 FROM identity WHERE provider=?)", input.Provider).Scan(&linked)
		if err != nil {
			fail(w, 500, "server_error")
			return
		}
		if !linked {
			fail(w, http.StatusPreconditionRequired, "provider_binding_required")
			return
		}
	}
	state := randomToken()
	a.mu.Lock()
	for key, value := range a.attempts {
		if time.Now().After(value.deadline) {
			delete(a.attempts, key)
		}
	}
	for key, value := range a.tickets {
		if time.Now().After(value.deadline) {
			delete(a.tickets, key)
		}
	}
	if len(a.attempts) >= 64 {
		a.mu.Unlock()
		fail(w, 429, "try_later")
		return
	}
	a.attempts[state] = attempt
	a.mu.Unlock()
	location := idp.config.AuthCodeURL(state, oauth2.S256ChallengeOption(attempt.verifier),
		oidc.Nonce(attempt.nonce), oauth2.SetAuthURLParam("prompt", "select_account"))
	send(w, 200, map[string]string{"url": location, "attempt": state})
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
	a.attempts[state] = attempt
	a.mu.Unlock()
	code := query.Get("code")
	success := code != "" && a.complete(r.Context(), attempt, code) == nil
	ticket := a.finishAttempt(state, success)
	a.renderReturn(w, r, ticket, true)
}

func (a *authService) finishAttempt(id string, success bool) string {
	a.mu.Lock()
	defer a.mu.Unlock()
	attempt, exists := a.attempts[id]
	if !exists {
		return ""
	}
	attempt.nonce, attempt.verifier, attempt.bindingSession = "", "", ""
	attempt.enroll = false
	attempt.failed = !success
	if success {
		attempt.ticket = randomToken()
		attempt.deadline = time.Now().Add(3 * time.Minute)
		a.tickets[attempt.ticket] = loginTicket{
			proof: attempt.proof, provider: attempt.provider, deadline: attempt.deadline, attempt: id,
		}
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
	if subtle.ConstantTimeCompare([]byte(digest(input.Verifier)), []byte(attempt.proof)) != 1 || attempt.failed {
		fail(w, 403, "authorization_unavailable")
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

func (a *authService) complete(ctx context.Context, attempt authAttempt, code string) error {
	idp := a.providers[attempt.provider]
	ctx = oidc.ClientContext(ctx, a.http)
	token, err := idp.config.Exchange(ctx, code, oauth2.VerifierOption(attempt.verifier))
	if err != nil {
		return err
	}
	raw, _ := token.Extra("id_token").(string)
	identity, err := idp.verifier.Verify(ctx, raw)
	if err != nil {
		return err
	}
	if identity.Nonce != attempt.nonce || identity.Subject == "" {
		return errors.New("invalid identity")
	}
	var details struct {
		Name          string `json:"name"`
		Picture       string `json:"picture"`
		Tenant        string `json:"tid"`
		Email         string `json:"email"`
		EmailVerified bool   `json:"email_verified"`
	}
	if err := identity.Claims(&details); err != nil {
		return err
	}
	if attempt.provider == "microsoft" && details.Tenant != consumerTenant {
		return errors.New("unexpected tenant")
	}
	attempt.enroll = a.ownerEnrollmentAllowed(attempt, details.Email, details.EmailVerified)
	if _, err := a.authorizeIdentity(ctx, attempt, identity.Subject); err != nil {
		return err
	}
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
	_, err = a.db.ExecContext(ctx, `UPDATE identity SET name=?,avatar=COALESCE(?,avatar) WHERE provider=? AND subject=?`,
		name, avatar, attempt.provider, identity.Subject)
	return err
}

func (a *authService) ownerEnrollmentAllowed(attempt authAttempt, email string, verified bool) bool {
	return a.ownerGoogleEmail != "" && attempt.provider == "google" && verified && strings.EqualFold(email, a.ownerGoogleEmail)
}

func (a *authService) authorizeIdentity(ctx context.Context, attempt authAttempt, subject string) (bool, error) {
	tx, err := a.db.BeginTx(ctx, nil)
	if err != nil {
		return false, err
	}
	defer tx.Rollback()
	var known string
	err = tx.QueryRowContext(ctx, "SELECT subject FROM identity WHERE provider=?", attempt.provider).Scan(&known)
	if err == nil {
		if known != subject {
			return false, errors.New("identity not authorized")
		}
		return true, nil
	}
	if err != sql.ErrNoRows {
		return false, err
	}
	var count int
	if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM identity").Scan(&count); err != nil {
		return false, err
	}
	if count == 0 {
		if !attempt.enroll {
			return false, errors.New("enrollment required")
		}
	} else {
		var linked string
		if !isToken(attempt.bindingSession) {
			return false, errors.New("binding required")
		}
		if err := tx.QueryRowContext(ctx, "SELECT provider FROM session WHERE token=? AND expires>?",
			digest(attempt.bindingSession), time.Now().Unix()).Scan(&linked); err != nil {
			return false, err
		}
	}
	defaultName := "Google 用户"
	if attempt.provider == "microsoft" {
		defaultName = "Microsoft 用户"
	}
	if _, err := tx.ExecContext(ctx, "INSERT INTO identity(provider,subject,name) VALUES(?,?,?)",
		attempt.provider, subject, defaultName); err != nil {
		return false, err
	}
	return true, tx.Commit()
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
	a.mu.Lock()
	ticket, found := a.tickets[input.Ticket]
	if !found || time.Now().After(ticket.deadline) || !isToken(input.Verifier) ||
		subtle.ConstantTimeCompare([]byte(digest(input.Verifier)), []byte(ticket.proof)) != 1 {
		a.mu.Unlock()
		fail(w, 403, "invalid_ticket")
		return
	}
	defer a.mu.Unlock()
	secret := randomToken()
	if _, err := a.db.ExecContext(r.Context(), "INSERT INTO session VALUES(?,?,?)", digest(secret), ticket.provider, time.Now().Add(30*24*time.Hour).Unix()); err != nil {
		fail(w, 500, "server_error")
		return
	}
	delete(a.tickets, input.Ticket)
	delete(a.attempts, ticket.attempt)
	send(w, 200, map[string]string{"token": secret})
}

func (a *authService) me(w http.ResponseWriter, r *http.Request, provider string) {
	var result profile
	result.Provider = provider
	result.Linked = []string{}
	result.Profiles = []linkedProfile{}
	if err := a.db.QueryRowContext(r.Context(), "SELECT name,avatar IS NOT NULL FROM identity WHERE provider=?", provider).
		Scan(&result.Name, &result.Avatar); err != nil {
		fail(w, 500, "server_error")
		return
	}
	rows, err := a.db.QueryContext(r.Context(), "SELECT provider, name, avatar IS NOT NULL FROM identity ORDER BY provider")
	if err != nil {
		fail(w, 500, "server_error")
		return
	}
	defer rows.Close()
	for rows.Next() {
		var item linkedProfile
		if rows.Scan(&item.Provider, &item.Name, &item.Avatar) != nil {
			fail(w, 500, "server_error")
			return
		}
		result.Linked = append(result.Linked, item.Provider)
		result.Profiles = append(result.Profiles, item)
	}
	if rows.Err() != nil {
		fail(w, 500, "server_error")
		return
	}
	send(w, 200, result)
}

func (a *authService) photo(w http.ResponseWriter, r *http.Request, provider string) {
	if target := r.URL.Query().Get("provider"); target != "" {
		if target != "google" && target != "microsoft" {
			fail(w, 400, "invalid_provider")
			return
		}
		provider = target
	}
	var photo []byte
	if err := a.db.QueryRowContext(r.Context(), "SELECT avatar FROM identity WHERE provider=?", provider).Scan(&photo); err != nil || len(photo) == 0 {
		fail(w, 404, "no_avatar")
		return
	}
	w.Header().Set("Content-Type", http.DetectContentType(photo))
	w.Write(photo)
}

func (a *authService) logout(w http.ResponseWriter, r *http.Request, _ string) {
	if _, err := a.db.ExecContext(r.Context(), "DELETE FROM session WHERE token=?", digest(bearer(r))); err != nil {
		fail(w, 500, "server_error")
		return
	}
	w.WriteHeader(204)
}

func (a *authService) required(handler func(http.ResponseWriter, *http.Request, string)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		provider, err := a.session(r.Context(), bearer(r))
		if err != nil {
			fail(w, 401, "session_required")
			return
		}
		handler(w, r, provider)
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
