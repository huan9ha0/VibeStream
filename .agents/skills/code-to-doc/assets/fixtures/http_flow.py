"""HTTP teaching fixture; no server is started when imported."""
import json
from http.server import BaseHTTPRequestHandler


class InvalidRequest(ValueError):
    pass


def parse_order(body: bytes) -> dict:
    data = json.loads(body)
    if not isinstance(data, dict):
        raise InvalidRequest("object required")
    quantity, price = data.get("quantity"), data.get("price_cents")
    if type(quantity) is not int or not 1 <= quantity <= 10:
        raise InvalidRequest("quantity must be 1..10")
    if type(price) is not int or price < 0:
        raise InvalidRequest("price_cents must be nonnegative")
    return {"quantity": quantity, "price_cents": price}


def quote(order: dict) -> dict:
    return {"total_cents": order["quantity"] * order["price_cents"]}


class Handler(BaseHTTPRequestHandler):
    def send_json(self, status: int, payload: dict) -> None:
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self) -> None:
        if self.path != "/quote":
            self.send_json(404, {"code": "NOT_FOUND"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 8192:
                raise InvalidRequest("body must be 1..8192 bytes")
            order = parse_order(self.rfile.read(length))
            payload = quote(order)
            status = 200
        except (ValueError, UnicodeError):
            status, payload = 400, {"code": "INVALID_REQUEST"}
        self.send_json(status, payload)
