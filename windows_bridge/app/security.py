from __future__ import annotations

import hmac
import logging
from typing import Optional

from fastapi import Depends, HTTPException, Request, WebSocket, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

bearer_scheme = HTTPBearer(auto_error=False)


def configure_logging(level: str = "INFO") -> logging.Logger:
    logging.basicConfig(
        level=getattr(logging, level.upper(), logging.INFO),
        format="%(asctime)s | %(levelname)s | %(name)s | %(message)s",
    )
    return logging.getLogger("aegis.bridge")


def _extract_bearer(header_value: Optional[str]) -> Optional[str]:
    if not header_value:
        return None
    parts = header_value.strip().split(" ", 1)
    if len(parts) == 2 and parts[0].lower() == "bearer":
        return parts[1].strip()
    return None


def verify_bearer_token(
    request: Request,
    credentials: Optional[HTTPAuthorizationCredentials] = Depends(bearer_scheme),
) -> str:
    expected_token: str = getattr(request.app.state, "bridge_token", "")
    if not expected_token or expected_token == "CHANGE_ME_TO_A_STRONG_RANDOM_TOKEN":
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Bridge bearer token is not configured on the Windows host (.env AEGIS_BRIDGE_TOKEN).",
        )
    if credentials is None or credentials.scheme.lower() != "bearer":
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Missing Bearer authentication token.",
            headers={"WWW-Authenticate": "Bearer"},
        )
    if not hmac.compare_digest(credentials.credentials.encode("utf-8"), expected_token.encode("utf-8")):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Invalid authentication token.",
        )
    return "authenticated"


async def verify_ws_token(websocket: WebSocket) -> bool:
    expected_token: str = getattr(websocket.app.state, "bridge_token", "")
    if not expected_token or expected_token == "CHANGE_ME_TO_A_STRONG_RANDOM_TOKEN":
        await websocket.close(code=status.WS_1013_TRY_AGAIN_LATER, reason="Bridge token not configured")
        return False

    token = _extract_bearer(websocket.headers.get("authorization"))
    if token is None:
        # Optional Sec-WebSocket-Protocol fallback: "bearer.<token>"
        proto_header = websocket.headers.get("sec-websocket-protocol", "")
        for item in [p.strip() for p in proto_header.split(",") if p.strip()]:
            if item.lower().startswith("bearer."):
                token = item[7:].strip()
                break

    if not token or not hmac.compare_digest(token.encode("utf-8"), expected_token.encode("utf-8")):
        await websocket.close(code=status.WS_1008_POLICY_VIOLATION, reason="Unauthorized WebSocket client")
        return False
    return True


def redact_secret(value: Optional[str]) -> str:
    if not value:
        return "<unset>"
    return "<redacted>"
