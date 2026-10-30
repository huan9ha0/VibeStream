"""MQ teaching fixture: Pika 1.3.2 channel supplied by caller; no broker startup."""
import json
import sqlite3
from concurrent.futures import ThreadPoolExecutor


class InvalidEvent(ValueError):
    pass


def decode_event(body: bytes) -> dict:
    try:
        data = json.loads(body)
        if not isinstance(data, dict) or not isinstance(data.get("event_id"), str):
            raise ValueError("event_id required")
        if not data["event_id"] or type(data.get("quantity")) is not int:
            raise ValueError("invalid event")
        return {"event_id": data["event_id"], "quantity": data["quantity"]}
    except (ValueError, UnicodeError) as exc:
        raise InvalidEvent("invalid event payload") from exc


def persist_event(command: dict, database: str) -> int:
    connection = sqlite3.connect(database)
    try:
        with connection:
            connection.execute(
                "CREATE TABLE IF NOT EXISTS receipt "
                "(event_id TEXT PRIMARY KEY, quantity INTEGER NOT NULL)"
            )
            cursor = connection.execute(
                "INSERT OR IGNORE INTO receipt(event_id, quantity) VALUES (?, ?)",
                (command["event_id"], command["quantity"]),
            )
            return cursor.rowcount
    finally:
        connection.close()


class ReceiptConsumer:
    def __init__(self, database: str):
        self.database = database
        self.pool = ThreadPoolExecutor(max_workers=1, thread_name_prefix="receipt")

    def on_message(self, channel, method, properties, body: bytes) -> None:
        try:
            command = decode_event(body)
            self.pool.submit(persist_event, command, self.database).result()
        except InvalidEvent:
            channel.basic_nack(method.delivery_tag, requeue=False)
        except sqlite3.Error:
            channel.basic_nack(method.delivery_tag, requeue=True)
        else:
            channel.basic_ack(method.delivery_tag)

    def consume(self, connection) -> None:
        channel = connection.channel()
        channel.queue_declare(queue="receipt", durable=True)
        channel.basic_qos(prefetch_count=1)
        channel.basic_consume(
            queue="receipt", on_message_callback=self.on_message, auto_ack=False
        )
        try:
            channel.start_consuming()
        finally:
            connection.close()
            self.pool.shutdown(wait=True)
