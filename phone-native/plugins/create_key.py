import secrets,hashlib
token="prk_"+secrets.token_urlsafe(32)
print("PRIVATE KEY — ONLY enter in your AI client's secure credential field:",token)
print("PUBLIC FINGERPRINT — share for owner registration:",hashlib.sha256(token.encode()).hexdigest())
