package main

import (
	"database/sql"
	"fmt"
)

// This ID is also used by clients upgrading from the single-account service.
const legacyAccountID = "legacy"

const accountSchema = `
	CREATE TABLE account (
		id TEXT PRIMARY KEY NOT NULL
	);
	CREATE TABLE identity (
		account_id TEXT NOT NULL REFERENCES account(id),
		provider TEXT NOT NULL, subject TEXT NOT NULL, name TEXT NOT NULL, avatar BLOB,
		PRIMARY KEY (provider, subject), UNIQUE (account_id, provider)
	);
	CREATE TABLE session (
		token TEXT PRIMARY KEY NOT NULL, account_id TEXT NOT NULL, provider TEXT NOT NULL, expires INTEGER NOT NULL,
		FOREIGN KEY (account_id, provider) REFERENCES identity(account_id, provider)
	);
	CREATE TABLE record (
		account_id TEXT NOT NULL REFERENCES account(id),
		key TEXT NOT NULL, revision INTEGER NOT NULL, stamp INTEGER NOT NULL, value BLOB,
		PRIMARY KEY (account_id, key), UNIQUE (account_id, revision)
	);
	CREATE TABLE operation (
		account_id TEXT NOT NULL REFERENCES account(id), id TEXT NOT NULL, revision INTEGER NOT NULL,
		PRIMARY KEY (account_id, id)
	);
	CREATE TABLE sync_clock (
		account_id TEXT PRIMARY KEY NOT NULL REFERENCES account(id), revision INTEGER NOT NULL
	);
	CREATE TABLE vault_key (
		account_id TEXT PRIMARY KEY NOT NULL REFERENCES account(id), key TEXT NOT NULL
	);`

func migrateStore(db *sql.DB) error {
	tx, err := db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()

	var version int
	if err := tx.QueryRow("PRAGMA user_version").Scan(&version); err != nil {
		return err
	}
	if version == 1 {
		return nil
	}
	if version != 0 {
		return fmt.Errorf("unsupported database version %d", version)
	}
	var legacy bool
	if err := tx.QueryRow("SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE type='table' AND name='identity')").Scan(&legacy); err != nil {
		return err
	}
	tables := []string{"identity", "session", "record", "operation", "sync_clock", "vault_key"}
	if legacy {
		var hasVaultKey bool
		if err := tx.QueryRow("SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE type='table' AND name='vault_key')").Scan(&hasVaultKey); err != nil {
			return err
		}
		if !hasVaultKey {
			// Older installations only have the passphrase-protected vault record.
			if _, err := tx.Exec("CREATE TABLE vault_key (id INTEGER PRIMARY KEY, key TEXT NOT NULL)"); err != nil {
				return err
			}
		}
		for _, name := range tables {
			if _, err := tx.Exec("ALTER TABLE " + name + " RENAME TO legacy_" + name); err != nil {
				return err
			}
		}
	}
	if _, err := tx.Exec(accountSchema); err != nil {
		return err
	}
	if legacy {
		statements := []string{
			"INSERT INTO account VALUES(?)",
			"INSERT INTO identity SELECT ?, provider, subject, name, avatar FROM legacy_identity",
			"INSERT INTO session SELECT token, ?, provider, expires FROM legacy_session",
			"INSERT INTO record SELECT ?, key, revision, stamp, value FROM legacy_record",
			"INSERT INTO operation SELECT ?, id, revision FROM legacy_operation",
			"INSERT INTO sync_clock SELECT ?, revision FROM legacy_sync_clock WHERE id=1",
			"INSERT INTO vault_key SELECT ?, key FROM legacy_vault_key WHERE id=1",
		}
		for _, statement := range statements {
			if _, err := tx.Exec(statement, legacyAccountID); err != nil {
				return err
			}
		}
		for _, name := range tables {
			if _, err := tx.Exec("DROP TABLE legacy_" + name); err != nil {
				return err
			}
		}
	}
	if _, err := tx.Exec("PRAGMA user_version=1"); err != nil {
		return err
	}
	return tx.Commit()
}
