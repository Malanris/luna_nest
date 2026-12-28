"""One independent administrator: scrypt, RFC 6238 TOTP, expiring server-side sessions."""
from __future__ import annotations
from contextlib import contextmanager
import base64
import hashlib
import hmac
import secrets
import sqlite3
import time
from pathlib import Path

SESSION_MAX = 15*60
IDLE_MAX = 5*60
RATE_WINDOW = 15*60
RATE_ATTEMPTS = 5
GLOBAL_ATTEMPTS = 50

def password_hash(password, salt):
    if not isinstance(password, str) or not 1 <= len(password.encode("utf-8")) <= 1024:
        raise ValueError("Invalid password")
    return hashlib.scrypt(password.encode(), salt=salt, n=2**15, r=8, p=1, maxmem=64*1024*1024).hex()

def new_credentials(password):
    if len(password) < 14:
        raise ValueError("Use at least 14 characters")
    salt=secrets.token_bytes(16)
    return {"salt":salt.hex(),"password_hash":password_hash(password,salt),
            "totp_secret":base64.b32encode(secrets.token_bytes(20)).decode().rstrip("="),
            "generation":secrets.token_hex(16)}

def counter_code(secret, counter, digits=6):
    key=base64.b32decode(secret+"="*((-len(secret))%8),casefold=False)
    mac=hmac.digest(key,counter.to_bytes(8,"big"),"sha1")
    off=mac[-1]&15
    return str((int.from_bytes(mac[off:off+4],"big")&0x7fffffff)%(10**digits)).zfill(digits)

def accepted_counter(secret, code, now, last=-1):
    if len(code)!=6 or not code.isascii() or not code.isdigit():
        return None
    clock=int(now)//30
    for cnt in (clock,clock-1,clock+1):
        if cnt>=0 and cnt>last and hmac.compare_digest(code,counter_code(secret,cnt)):
            return cnt
    return None

def token_hash(token):
    return hashlib.sha256(token.encode()).hexdigest()

class AuthStore:
    def __init__(self, path, config, clock=time.time):
        self.path=Path(path); self.config=config; self.clock=clock
        with self.db() as d:
            d.executescript("""CREATE TABLE IF NOT EXISTS attempts(peer TEXT,ts REAL);
            CREATE INDEX IF NOT EXISTS attempt_ts ON attempts(ts);
            CREATE TABLE IF NOT EXISTS replay(generation TEXT PRIMARY KEY,counter INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS sessions(token TEXT PRIMARY KEY, csrf TEXT NOT NULL,
            generation TEXT NOT NULL, created REAL NOT NULL, last REAL NOT NULL);""")
    @contextmanager
    def db(self):
        conn=sqlite3.connect(self.path,timeout=10)
        conn.row_factory=sqlite3.Row
        try:
            with conn:
                yield conn
        finally:
            conn.close()
    def check_credentials(self, password, code, peer):
        """Reserve attempt before expensive work; check/replay in an atomic transaction."""
        now=self.clock()
        with self.db() as d:
            d.execute("BEGIN IMMEDIATE")
            d.execute("DELETE FROM attempts WHERE ts < ?",(now-RATE_WINDOW,))
            if d.execute("SELECT COUNT(*) FROM attempts WHERE peer=?",(peer,)).fetchone()[0]>=RATE_ATTEMPTS or d.execute("SELECT COUNT(*) FROM attempts").fetchone()[0]>=GLOBAL_ATTEMPTS:
                return False
            rowid=d.execute("INSERT INTO attempts VALUES(?,?)",(peer,now)).lastrowid
        try:
            actual=password_hash(password,bytes.fromhex(self.config["salt"]))
        except (ValueError,TypeError):
            return False
        if not hmac.compare_digest(actual,self.config["password_hash"]):
            return False
        with self.db() as d:
            d.execute("BEGIN IMMEDIATE")
            gen=self.config["generation"]
            row=d.execute("SELECT counter FROM replay WHERE generation=?",(gen,)).fetchone()
            counter=accepted_counter(self.config["totp_secret"],code,now,row[0] if row else -1)
            if counter is None:
                return False
            d.execute("INSERT INTO replay VALUES(?,?) ON CONFLICT(generation) DO UPDATE SET counter=excluded.counter",(gen,counter))
            d.execute("DELETE FROM attempts WHERE peer=?",(peer,))
            return True
    def issue(self):
        now=self.clock()
        token=secrets.token_urlsafe(32)
        csrf=secrets.token_urlsafe(32)
        with self.db() as d:
            d.execute("DELETE FROM sessions") # sole operator; new login invalidates old sessions
            d.execute("INSERT INTO sessions VALUES(?,?,?,?,?)",(token_hash(token),csrf,self.config["generation"],now,now))
        return token
    def session(self,token):
        if not isinstance(token,str) or not 20<=len(token)<=100:
            return None
        now=self.clock()
        with self.db() as d:
            d.execute("BEGIN IMMEDIATE")
            d.execute("DELETE FROM sessions WHERE generation!=? OR created<? OR last<? OR created>? OR last>?",
                      (self.config["generation"],now-SESSION_MAX,now-IDLE_MAX,now,now))
            row=d.execute("SELECT csrf,created FROM sessions WHERE token=?",(token_hash(token),)).fetchone()
            if row:
                d.execute("UPDATE sessions SET last=? WHERE token=?",(now,token_hash(token)))
                return dict(row)
        return None
    def logout(self,token):
        with self.db() as d:
            d.execute("DELETE FROM sessions WHERE token=?",(token_hash(token),))
