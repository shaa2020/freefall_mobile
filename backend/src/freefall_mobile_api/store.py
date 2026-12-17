"""Conversation persistence (SQLite for development).

Tenant isolation lives here: every read and write takes the caller's user id
and filters on it, so a conversation id from another user is simply "not
found". The interface is small on purpose so Phase 9 can put Postgres behind
it.
"""

from __future__ import annotations

import sqlite3
import threading
import time
import uuid
from dataclasses import asdict, dataclass
from pathlib import Path

SCHEMA = """
CREATE TABLE IF NOT EXISTS conversations (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  title TEXT NOT NULL,
  created_at REAL NOT NULL,
  updated_at REAL NOT NULL
);
CREATE INDEX IF NOT EXISTS conversations_user ON conversations(user_id, updated_at DESC);
CREATE TABLE IF NOT EXISTS messages (
  id TEXT PRIMARY KEY,
  conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL,
  role TEXT NOT NULL CHECK (role IN ('user', 'assistant')),
  content TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('complete', 'streaming', 'cancelled', 'error')),
  model TEXT,
  input_tokens INTEGER,
  output_tokens INTEGER,
  created_at REAL NOT NULL,
  fallback_from TEXT
);
CREATE INDEX IF NOT EXISTS messages_conversation ON messages(conversation_id, created_at);
"""

TITLE_CHARS = 60


@dataclass
class Conversation:
    id: str
    title: str
    created_at: float
    updated_at: float

    def dict(self) -> dict:
        return asdict(self)


@dataclass
class StoredMessage:
    id: str
    conversation_id: str
    role: str
    content: str
    status: str
    model: str | None
    input_tokens: int | None
    output_tokens: int | None
    created_at: float
    # The model that was asked first and failed, when a backup model answered.
    fallback_from: str | None = None

    def dict(self) -> dict:
        return asdict(self)


def title_from(text: str) -> str:
    line = " ".join(text.split())
    return line if len(line) <= TITLE_CHARS else line[: TITLE_CHARS - 1].rstrip() + "…"


class Store:
    def __init__(self, path: Path | str):
        self.path = str(path)
        if self.path != ":memory:":
            Path(self.path).parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.Lock()
        self._db = sqlite3.connect(self.path, check_same_thread=False, isolation_level=None)
        self._db.row_factory = sqlite3.Row
        self._db.execute("PRAGMA foreign_keys = ON")
        if self.path != ":memory:":
            self._db.execute("PRAGMA journal_mode = WAL")
        self._db.executescript(SCHEMA)
        self._migrate()
        # A server that stopped mid-reply leaves 'streaming' rows behind.
        self._db.execute("UPDATE messages SET status = 'error' WHERE status = 'streaming'")

    def _migrate(self) -> None:
        """Bring a database made by an earlier version up to this schema."""
        columns = {r["name"] for r in self._db.execute("PRAGMA table_info(messages)")}
        if "fallback_from" not in columns:
            self._db.execute("ALTER TABLE messages ADD COLUMN fallback_from TEXT")

    def close(self) -> None:
        with self._lock:
            self._db.close()

    # -- conversations ----------------------------------------------------
    def create_conversation(self, user_id: str, title: str = "New conversation") -> Conversation:
        now = time.time()
        conv = Conversation(str(uuid.uuid4()), title_from(title) or "New conversation", now, now)
        with self._lock:
            self._db.execute(
                "INSERT INTO conversations (id, user_id, title, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                (conv.id, user_id, conv.title, now, now),
            )
        return conv

    def get_conversation(self, user_id: str, conversation_id: str) -> Conversation | None:
        with self._lock:
            row = self._db.execute(
                "SELECT id, title, created_at, updated_at FROM conversations WHERE id = ? AND user_id = ?",
                (conversation_id, user_id),
            ).fetchone()
        return Conversation(**dict(row)) if row else None

    def list_conversations(self, user_id: str, limit: int = 50, query: str | None = None) -> list[Conversation]:
        sql = "SELECT id, title, created_at, updated_at FROM conversations WHERE user_id = ?"
        args: list = [user_id]
        if query:
            like = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            sql += (
                " AND (title LIKE ? ESCAPE '\\' OR id IN (SELECT conversation_id FROM messages"
                " WHERE user_id = ? AND content LIKE ? ESCAPE '\\'))"
            )
            args += [like, user_id, like]
        sql += " ORDER BY updated_at DESC LIMIT ?"
        args.append(max(1, min(limit, 200)))
        with self._lock:
            rows = self._db.execute(sql, args).fetchall()
        return [Conversation(**dict(r)) for r in rows]

    def rename_conversation(self, user_id: str, conversation_id: str, title: str) -> Conversation | None:
        with self._lock:
            cur = self._db.execute(
                "UPDATE conversations SET title = ?, updated_at = ? WHERE id = ? AND user_id = ?",
                (title_from(title), time.time(), conversation_id, user_id),
            )
        return self.get_conversation(user_id, conversation_id) if cur.rowcount else None

    def delete_conversation(self, user_id: str, conversation_id: str) -> bool:
        with self._lock:
            cur = self._db.execute(
                "DELETE FROM conversations WHERE id = ? AND user_id = ?", (conversation_id, user_id)
            )
        return cur.rowcount > 0

    # -- messages ---------------------------------------------------------
    def add_message(
        self,
        user_id: str,
        conversation_id: str,
        role: str,
        content: str,
        status: str = "complete",
        model: str | None = None,
    ) -> StoredMessage:
        now = time.time()
        msg = StoredMessage(str(uuid.uuid4()), conversation_id, role, content, status, model, None, None, now)
        with self._lock:
            owned = self._db.execute(
                "SELECT 1 FROM conversations WHERE id = ? AND user_id = ?", (conversation_id, user_id)
            ).fetchone()
            if not owned:
                raise KeyError(conversation_id)
            self._db.execute(
                "INSERT INTO messages (id, conversation_id, user_id, role, content, status, model, created_at)"
                " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                (msg.id, conversation_id, user_id, role, content, status, model, now),
            )
            self._db.execute(
                "UPDATE conversations SET updated_at = ? WHERE id = ? AND user_id = ?", (now, conversation_id, user_id)
            )
        return msg

    def finish_message(
        self,
        user_id: str,
        message_id: str,
        content: str,
        status: str,
        input_tokens: int | None = None,
        output_tokens: int | None = None,
        model: str | None = None,
        fallback_from: str | None = None,
    ) -> None:
        """Store the final text. `model` replaces the stored one when a backup model answered."""
        with self._lock:
            self._db.execute(
                "UPDATE messages SET content = ?, status = ?, input_tokens = ?, output_tokens = ?,"
                " model = COALESCE(?, model), fallback_from = ? WHERE id = ? AND user_id = ?",
                (content, status, input_tokens, output_tokens, model, fallback_from, message_id, user_id),
            )

    def messages(self, user_id: str, conversation_id: str, limit: int | None = None) -> list[StoredMessage]:
        sql = (
            "SELECT id, conversation_id, role, content, status, model, input_tokens, output_tokens, created_at,"
            " fallback_from FROM messages WHERE conversation_id = ? AND user_id = ? ORDER BY created_at"
        )
        with self._lock:
            rows = self._db.execute(sql, (conversation_id, user_id)).fetchall()
        msgs = [StoredMessage(**dict(r)) for r in rows]
        return msgs[-limit:] if limit else msgs
