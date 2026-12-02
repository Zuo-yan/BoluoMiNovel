package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/mail"
	"net/smtp"
	"os"
	"strings"
	"time"
	"unicode/utf8"
)

const (
	feedbackBodyMaxBytes  = 16 << 10
	feedbackMaxErrorRunes = 500
)

type feedbackRequest struct {
	Category       string `json:"category"`
	Content        string `json:"content"`
	Contact        string `json:"contact"`
	AppVersion     string `json:"appVersion"`
	AndroidVersion string `json:"androidVersion"`
	DeviceModel    string `json:"deviceModel"`
	ExtraContext   string `json:"extraContext"`
	ClientID       string `json:"client_id"`
}

type feedbackRecord struct {
	ID             string
	CreatedAt      int64
	AccountID      string
	AccountScope   string
	Provider       string
	Category       string
	Content        string
	Contact        string
	AppVersion     string
	AndroidVersion string
	DeviceModel    string
	ExtraContext   string
	ClientID       string
}

type mailDeliveryError struct {
	code string
	err  error
}

func (e *mailDeliveryError) Error() string { return e.code }

func (e *mailDeliveryError) Unwrap() error { return e.err }

func safeMailErrorCode(err error) string {
	if err == nil {
		return ""
	}
	var me *mailDeliveryError
	if errors.As(err, &me) && me.code != "" {
		return me.code
	}
	return "mail_delivery_failed"
}

type feedbackEmail struct {
	From    string
	To      string
	Subject string
	Body    string
}

type feedbackMailer interface {
	configured() bool
	send(ctx context.Context, msg feedbackEmail) error
}

type feedbackService struct {
	db      *sql.DB
	auth    *authService
	limiter *ipRateLimiter
	mailer  feedbackMailer
	to      string
	from    string
}

func newFeedbackService(db *sql.DB, auth *authService, httpClient *http.Client) *feedbackService {
	cfg := loadFeedbackMailConfigFromEnv(httpClient)
	return &feedbackService{
		db:      db,
		auth:    auth,
		limiter: newFeedbackLimiter(),
		mailer:  cfg.mailer,
		to:      cfg.to,
		from:    cfg.from,
	}
}

type feedbackMailConfig struct {
	to     string
	from   string
	mailer feedbackMailer
}

func loadFeedbackMailConfigFromEnv(httpClient *http.Client) feedbackMailConfig {
	to := sanitizeHeader(os.Getenv("NOVEL_FEEDBACK_TO"))
	from := sanitizeHeader(os.Getenv("NOVEL_FEEDBACK_FROM"))
	resendKey := strings.TrimSpace(os.Getenv("NOVEL_RESEND_API_KEY"))
	smtpHost := sanitizeHeader(os.Getenv("NOVEL_SMTP_HOST"))
	smtpPort := sanitizeHeader(os.Getenv("NOVEL_SMTP_PORT"))
	smtpUser := sanitizeHeader(os.Getenv("NOVEL_SMTP_USER"))
	smtpPass := os.Getenv("NOVEL_SMTP_PASS")

	if smtpPort == "" {
		smtpPort = "465"
	}
	if from == "" && smtpHost != "" && strings.Contains(smtpUser, "@") {
		from = smtpUser
	}

	var channels []feedbackMailer
	if to != "" && from != "" && resendKey != "" {
		client := httpClient
		if client == nil {
			client = &http.Client{Timeout: 10 * time.Second}
		}
		channels = append(channels, &resendMailer{
			endpoint: "https://api.resend.com/emails",
			apiKey:   resendKey,
			http:     client,
		})
	}
	if to != "" && from != "" && smtpHost != "" {
		channels = append(channels, &smtpMailer{
			host: smtpHost,
			port: smtpPort,
			user: smtpUser,
			pass: smtpPass,
		})
	}

	return feedbackMailConfig{
		to:     to,
		from:   from,
		mailer: &multiChannelMailer{channels: channels},
	}
}

type multiChannelMailer struct {
	channels []feedbackMailer
}

func (m *multiChannelMailer) configured() bool {
	if m == nil {
		return false
	}
	for _, ch := range m.channels {
		if ch != nil && ch.configured() {
			return true
		}
	}
	return false
}

func (m *multiChannelMailer) send(ctx context.Context, msg feedbackEmail) error {
	if !m.configured() {
		return &mailDeliveryError{code: "mail_not_configured"}
	}
	var codes []string
	for _, ch := range m.channels {
		if ch == nil || !ch.configured() {
			continue
		}
		if err := ch.send(ctx, msg); err == nil {
			return nil
		} else {
			codes = append(codes, safeMailErrorCode(err))
		}
	}
	return &mailDeliveryError{code: strings.Join(codes, ";")}
}

type resendMailer struct {
	endpoint string
	apiKey   string
	http     *http.Client
}

func (m *resendMailer) configured() bool {
	return m != nil && m.apiKey != "" && m.endpoint != ""
}

func (m *resendMailer) send(ctx context.Context, msg feedbackEmail) error {
	payload := struct {
		From    string   `json:"from"`
		To      []string `json:"to"`
		Subject string   `json:"subject"`
		Text    string   `json:"text"`
	}{
		From:    sanitizeHeader(msg.From),
		To:      []string{sanitizeHeader(msg.To)},
		Subject: sanitizeHeader(msg.Subject),
		Text:    msg.Body,
	}
	raw, err := json.Marshal(payload)
	if err != nil {
		return &mailDeliveryError{code: "resend_marshal_error", err: err}
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, m.endpoint, bytes.NewReader(raw))
	if err != nil {
		return &mailDeliveryError{code: "resend_request_build_error", err: err}
	}
	req.Header.Set("Authorization", "Bearer "+m.apiKey)
	req.Header.Set("Content-Type", "application/json")
	res, err := m.http.Do(req)
	if err != nil {
		return &mailDeliveryError{code: "resend_request_failed", err: err}
	}
	defer res.Body.Close()
	if res.StatusCode < 200 || res.StatusCode >= 300 {
		_, _ = io.Copy(io.Discard, io.LimitReader(res.Body, 512))
		code := "resend_http_error"
		if res.StatusCode >= 500 {
			code = "resend_http_5xx"
		} else if res.StatusCode >= 400 {
			code = "resend_http_4xx"
		}
		return &mailDeliveryError{code: code}
	}
	return nil
}

type smtpMailer struct {
	host string
	port string
	user string
	pass string
}

func (m *smtpMailer) configured() bool {
	return m != nil && m.host != "" && m.port != ""
}

func (m *smtpMailer) send(ctx context.Context, msg feedbackEmail) error {
	fromHeader := sanitizeHeader(msg.From)
	toHeader := sanitizeHeader(msg.To)
	fromAddr, err := mail.ParseAddress(fromHeader)
	if err != nil {
		return &mailDeliveryError{code: "smtp_invalid_address", err: err}
	}
	toAddr, err := mail.ParseAddress(toHeader)
	if err != nil {
		return &mailDeliveryError{code: "smtp_invalid_address", err: err}
	}

	deadline, hasDeadline := ctx.Deadline()
	if !hasDeadline {
		deadline = time.Now().Add(15 * time.Second)
	}

	addr := net.JoinHostPort(m.host, m.port)
	tlsCfg := &tls.Config{ServerName: m.host, MinVersion: tls.VersionTLS12}

	var conn net.Conn
	if m.port == "465" {
		dialer := &tls.Dialer{
			NetDialer: &net.Dialer{Timeout: 10 * time.Second},
			Config:    tlsCfg,
		}
		conn, err = dialer.DialContext(ctx, "tcp", addr)
	} else {
		dialer := &net.Dialer{Timeout: 10 * time.Second}
		conn, err = dialer.DialContext(ctx, "tcp", addr)
	}
	if err != nil {
		return &mailDeliveryError{code: "smtp_dial_failed", err: err}
	}
	defer conn.Close()
	_ = conn.SetDeadline(deadline)

	client, err := smtp.NewClient(conn, m.host)
	if err != nil {
		return &mailDeliveryError{code: "smtp_client_failed", err: err}
	}
	defer client.Close()

	if m.port != "465" {
		ok, _ := client.Extension("STARTTLS")
		if !ok {
			return &mailDeliveryError{code: "smtp_starttls_unsupported", err: errors.New("STARTTLS unsupported")}
		}
		if err := client.StartTLS(tlsCfg); err != nil {
			return &mailDeliveryError{code: "smtp_starttls_failed", err: err}
		}
	}
	if m.user != "" || m.pass != "" {
		auth := smtp.PlainAuth("", m.user, m.pass, m.host)
		if err := client.Auth(auth); err != nil {
			return &mailDeliveryError{code: "smtp_auth_failed", err: err}
		}
	}
	if err := client.Mail(fromAddr.Address); err != nil {
		return &mailDeliveryError{code: "smtp_mail_from_failed", err: err}
	}
	if err := client.Rcpt(toAddr.Address); err != nil {
		return &mailDeliveryError{code: "smtp_rcpt_to_failed", err: err}
	}
	w, err := client.Data()
	if err != nil {
		return &mailDeliveryError{code: "smtp_data_failed", err: err}
	}
	rawMsg := formatSMTPMessage(fromHeader, toHeader, sanitizeHeader(msg.Subject), msg.Body)
	if _, err := w.Write(rawMsg); err != nil {
		_ = w.Close()
		return &mailDeliveryError{code: "smtp_write_failed", err: err}
	}
	if err := w.Close(); err != nil {
		return &mailDeliveryError{code: "smtp_data_close_failed", err: err}
	}
	if err := client.Quit(); err != nil {
		log.Printf("feedback smtp quit warning after delivery")
	}
	return nil
}

func formatSMTPMessage(from, to, subject, body string) []byte {
	encodedSubject := "=?UTF-8?B?" + base64.StdEncoding.EncodeToString([]byte(sanitizeHeader(subject))) + "?="
	normalizedBody := strings.ReplaceAll(strings.ReplaceAll(body, "\r\n", "\n"), "\r", "\n")
	crlfBody := strings.ReplaceAll(normalizedBody, "\n", "\r\n")

	var buf bytes.Buffer
	buf.WriteString("From: " + sanitizeHeader(from) + "\r\n")
	buf.WriteString("To: " + sanitizeHeader(to) + "\r\n")
	buf.WriteString("Subject: " + encodedSubject + "\r\n")
	buf.WriteString("Date: " + time.Now().UTC().Format(time.RFC1123Z) + "\r\n")
	buf.WriteString("MIME-Version: 1.0\r\n")
	buf.WriteString("Content-Type: text/plain; charset=UTF-8\r\n")
	buf.WriteString("Content-Transfer-Encoding: 8bit\r\n")
	buf.WriteString("\r\n")
	buf.WriteString(crlfBody)
	return buf.Bytes()
}

func (s *feedbackService) handleSubmit(w http.ResponseWriter, r *http.Request) {
	if s.limiter != nil && !s.limiter.allow(clientIP(r)) {
		fail(w, http.StatusTooManyRequests, "rate_limited")
		return
	}

	var req feedbackRequest
	if !decode(w, r, &req, feedbackBodyMaxBytes) {
		return
	}

	switch req.Category {
	case "bug", "suggestion", "contact":
	default:
		fail(w, http.StatusBadRequest, "invalid_category")
		return
	}

	content := sanitizeMultiline(req.Content)
	contentRunes := utf8.RuneCountInString(content)
	if contentRunes < 5 || contentRunes > 3000 {
		fail(w, http.StatusBadRequest, "invalid_content")
		return
	}

	contact := sanitizeSingleLine(req.Contact)
	appVersion := sanitizeSingleLine(req.AppVersion)
	androidVersion := sanitizeSingleLine(req.AndroidVersion)
	deviceModel := sanitizeSingleLine(req.DeviceModel)
	extraContext := sanitizeMultiline(req.ExtraContext)

	clientID := strings.TrimSpace(req.ClientID)
	if !isValidClientID(clientID) {
		fail(w, http.StatusBadRequest, "invalid_request")
		return
	}

	if utf8.RuneCountInString(contact) > 120 ||
		utf8.RuneCountInString(appVersion) > 64 ||
		utf8.RuneCountInString(androidVersion) > 64 ||
		utf8.RuneCountInString(deviceModel) > 120 ||
		utf8.RuneCountInString(extraContext) > 1000 {
		fail(w, http.StatusBadRequest, "invalid_request")
		return
	}

	var maskedAccountID, accountScope, providerName string
	if s.auth != nil {
		if token := bearer(r); token != "" {
			if session, err := s.auth.session(r.Context(), token); err == nil {
				maskedAccountID = maskAccountID(session.accountID)
				accountScope = digest(session.accountID)
				providerName = sanitizeHeader(session.provider)
			}
		}
	}

	if clientID != "" {
		existingID, existingStatus, err := s.lookupByClientID(r.Context(), accountScope, clientID)
		if err == nil {
			send(w, http.StatusOK, map[string]any{
				"id":        existingID,
				"delivered": existingStatus == "sent",
			})
			return
		}
		if !errors.Is(err, sql.ErrNoRows) {
			fail(w, http.StatusInternalServerError, "server_error")
			return
		}
	}

	rec := feedbackRecord{
		ID:             newFeedbackID(),
		CreatedAt:      time.Now().Unix(),
		AccountID:      maskedAccountID,
		AccountScope:   accountScope,
		Provider:       providerName,
		Category:       req.Category,
		Content:        content,
		Contact:        contact,
		AppVersion:     appVersion,
		AndroidVersion: androidVersion,
		DeviceModel:    deviceModel,
		ExtraContext:   extraContext,
		ClientID:       clientID,
	}

	initialStatus := "pending"
	if s.mailer == nil || !s.mailer.configured() || s.to == "" {
		initialStatus = "stored_pending_mail"
	}

	if _, err := s.db.ExecContext(r.Context(), `
		INSERT INTO feedback(
			id, created_at, account_id, account_scope, provider, category, content,
			contact, app_version, android_version, device_model, extra_context,
			client_id, delivery_status, delivery_error
		) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)`,
		rec.ID, rec.CreatedAt, rec.AccountID, rec.AccountScope, rec.Provider, rec.Category, rec.Content,
		rec.Contact, rec.AppVersion, rec.AndroidVersion, rec.DeviceModel, rec.ExtraContext,
		rec.ClientID, initialStatus, "",
	); err != nil {
		if clientID != "" {
			if existingID, existingStatus, lookupErr := s.lookupByClientID(r.Context(), accountScope, clientID); lookupErr == nil {
				send(w, http.StatusOK, map[string]any{
					"id":        existingID,
					"delivered": existingStatus == "sent",
				})
				return
			}
		}
		fail(w, http.StatusInternalServerError, "server_error")
		return
	}

	delivered := false
	if initialStatus == "pending" {
		mailCtx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
		defer cancel()
		err := s.mailer.send(mailCtx, buildFeedbackEmail(s.from, s.to, rec))
		if err == nil {
			delivered = true
			if _, dbErr := s.db.ExecContext(r.Context(),
				"UPDATE feedback SET delivery_status=?, delivery_error='' WHERE id=?", "sent", rec.ID); dbErr != nil {
				log.Printf("feedback %s status update failed", rec.ID)
			}
		} else {
			errCode := truncateRunes(safeMailErrorCode(err), feedbackMaxErrorRunes)
			log.Printf("feedback %s mail delivery failed: %s", rec.ID, errCode)
			if _, dbErr := s.db.ExecContext(r.Context(),
				"UPDATE feedback SET delivery_status=?, delivery_error=? WHERE id=?", "failed", errCode, rec.ID); dbErr != nil {
				log.Printf("feedback %s error update failed", rec.ID)
			}
		}
	}

	send(w, http.StatusOK, map[string]any{
		"id":        rec.ID,
		"delivered": delivered,
	})
}

func (s *feedbackService) lookupByClientID(ctx context.Context, accountScope, clientID string) (string, string, error) {
	var id, status string
	err := s.db.QueryRowContext(ctx, "SELECT id, delivery_status FROM feedback WHERE account_scope=? AND client_id=?", accountScope, clientID).Scan(&id, &status)
	return id, status, err
}

func isValidClientID(id string) bool {
	if id == "" {
		return true
	}
	if len(id) < 16 || len(id) > 64 {
		return false
	}
	for i := 0; i < len(id); i++ {
		c := id[i]
		isAlphaNum := (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
		if !isAlphaNum && c != '-' && c != '_' {
			return false
		}
	}
	return true
}

func buildFeedbackEmail(from, to string, rec feedbackRecord) feedbackEmail {
	categoryLabel := map[string]string{
		"bug":        "Bug 反馈",
		"suggestion": "功能建议",
		"contact":    "联系交流",
	}[rec.Category]
	if categoryLabel == "" {
		categoryLabel = rec.Category
	}

	accountLine := "匿名用户"
	if rec.AccountID != "" {
		if rec.Provider != "" {
			accountLine = rec.AccountID + " (" + rec.Provider + ")"
		} else {
			accountLine = rec.AccountID
		}
	}

	var b strings.Builder
	b.WriteString("反馈编号: " + rec.ID + "\n")
	b.WriteString("提交时间 (UTC): " + time.Unix(rec.CreatedAt, 0).UTC().Format(time.RFC3339) + "\n")
	b.WriteString("反馈类型: " + categoryLabel + " (" + rec.Category + ")\n")
	b.WriteString("提交账号: " + accountLine + "\n")
	if rec.Contact != "" {
		b.WriteString("联系方式: " + rec.Contact + "\n")
	}
	if rec.AppVersion != "" {
		b.WriteString("应用版本: " + rec.AppVersion + "\n")
	}
	if rec.AndroidVersion != "" {
		b.WriteString("系统版本: " + rec.AndroidVersion + "\n")
	}
	if rec.DeviceModel != "" {
		b.WriteString("设备型号: " + rec.DeviceModel + "\n")
	}
	if rec.ExtraContext != "" {
		b.WriteString("附加上下文:\n" + rec.ExtraContext + "\n")
	}
	b.WriteString("\n--- 反馈正文 ---\n")
	b.WriteString(rec.Content)
	b.WriteString("\n")

	subject := fmt.Sprintf("[菠萝蜜反馈][%s] %s", categoryLabel, rec.ID)
	return feedbackEmail{
		From:    sanitizeHeader(from),
		To:      sanitizeHeader(to),
		Subject: sanitizeHeader(subject),
		Body:    b.String(),
	}
}

func newFeedbackID() string {
	tok := randomToken()
	if len(tok) > 16 {
		tok = tok[:16]
	}
	return "fb_" + tok
}

func maskAccountID(id string) string {
	id = sanitizeHeader(id)
	if id == "" {
		return ""
	}
	runes := []rune(id)
	if len(runes) <= 10 {
		return id
	}
	return string(runes[:6]) + "..." + string(runes[len(runes)-4:])
}

// sanitizeHeader removes CR, LF, NUL and all other ASCII control characters to prevent header injection.
func sanitizeHeader(s string) string {
	var b strings.Builder
	b.Grow(len(s))
	for _, r := range s {
		if r < 0x20 || r == 0x7f {
			continue
		}
		b.WriteRune(r)
	}
	return strings.TrimSpace(b.String())
}

// sanitizeSingleLine collapses newlines/tabs into spaces, removes control chars, and trims whitespace.
func sanitizeSingleLine(s string) string {
	var b strings.Builder
	b.Grow(len(s))
	for _, r := range s {
		switch {
		case r == '\r' || r == '\n' || r == '\t':
			b.WriteByte(' ')
		case r < 0x20 || r == 0x7f:
			continue
		default:
			b.WriteRune(r)
		}
	}
	return strings.TrimSpace(b.String())
}

// sanitizeMultiline normalizes CRLF/CR to LF, strips dangerous control chars while keeping \n and \t, and trims.
func sanitizeMultiline(s string) string {
	s = strings.ReplaceAll(s, "\r\n", "\n")
	s = strings.ReplaceAll(s, "\r", "\n")
	var b strings.Builder
	b.Grow(len(s))
	for _, r := range s {
		if (r < 0x20 && r != '\n' && r != '\t') || r == 0x7f {
			continue
		}
		b.WriteRune(r)
	}
	return strings.TrimSpace(b.String())
}

func truncateRunes(s string, max int) string {
	if max <= 0 {
		return ""
	}
	runes := []rune(s)
	if len(runes) <= max {
		return s
	}
	return string(runes[:max])
}
