"""Export the draft contract separately from the live HTTP endpoints."""

import json
import re
from pathlib import Path
from typing import Literal
from uuid import UUID

from pydantic import BaseModel

from english_app.config import Settings
from english_app.main import create_app


class Voice(BaseModel):
    kind: Literal["voice"]
    audio_upload_id: UUID


class Text(BaseModel):
    kind: Literal["text"]
    text: str


class SubmitTurn(BaseModel):
    client_turn_id: UUID
    input: Voice | Text
    request_tts: bool


class Error(BaseModel):
    code: str
    message: str | None = None
    retryable: bool
    request_id: str
    details: dict


class ErrorEnvelope(BaseModel):
    error: Error


def content(examples, schema=None):
    return {
        "application/json": {
            "schema": schema or {"type": "object"},
            "examples": {name: {"value": value} for name, value in examples.items()},
        }
    }


def parameter(name, location, kind="uuid"):
    return {
        "name": name,
        "in": location,
        "required": location != "query",
        "schema": {"type": "string", "format": "uuid"}
        if kind == "uuid"
        else {"type": kind},
    }


def generate():
    doc = Path("../docs/architecture/api-contract.md").read_text()
    examples = [
        json.loads(raw) for raw in re.findall(r"```json\n(.*?)\n```", doc, re.DOTALL)
    ]
    (
        consent,
        session,
        created,
        upload,
        destination,
        voice,
        text,
        queued,
        completed,
        due,
        grade,
        review,
        today,
        access,
        expired,
    ) = examples
    for sample in (voice, text):
        SubmitTurn.model_validate(sample)
    ErrorEnvelope.model_validate(expired)

    requests = {
        "/consents": {"consent": consent},
        "/sessions": {"create": session},
        "/uploads": {"upload": upload},
        "/sessions/{id}/turns": {"voice": voice, "text": text},
        "/cards/{id}/reviews": {"grade": grade},
    }
    responses = {
        ("post", "/consents"): {
            "policy_version": consent["policy_version"],
            "accepted_at": "2026-01-15T09:59:00Z",
            "optional_analytics": consent["optional_analytics"],
        },
        ("post", "/sessions"): created,
        ("get", "/sessions/{id}"): created,
        ("post", "/uploads"): destination,
        ("post", "/sessions/{id}/turns"): queued,
        ("get", "/turns/{id}"): completed,
        ("get", "/reviews/due"): due,
        ("post", "/cards/{id}/reviews"): review,
        ("get", "/cards/{id}"): review["card"],
        ("get", "/practice/today"): today,
        ("get", "/entitlements"): access,
    }
    schema = create_app(Settings("postgresql://localhost/schema")).openapi()
    components = schema["components"]
    components["securitySchemes"] = {"bearer": {"type": "http", "scheme": "bearer"}}
    for model in (SubmitTurn, ErrorEnvelope):
        definition = model.model_json_schema(
            ref_template="#/components/schemas/{model}"
        )
        components["schemas"].update(definition.pop("$defs", {}))
        components["schemas"][model.__name__] = definition
    components["responses"] = {
        "ApiError": {
            "description": "Machine-readable failure",
            "content": content({}, {"$ref": "#/components/schemas/ErrorEnvelope"}),
        },
    }
    inventory = re.findall(
        r"^\| (GET|POST|PATCH|DELETE) \| (\S+) \| (.+?) \| ([0-9/]+) \|$",
        doc,
        re.MULTILINE,
    )
    for verb, endpoint, summary, codes in inventory:
        path, _, query = endpoint.partition("?")
        if path.endswith("/events"):
            continue  # optional post-MVP SSE
        method = verb.lower()
        params = [parameter("id", "path")] if "{id}" in path else []
        if query:
            params.append(parameter("cursor", "query", "string"))
            if "limit=" in query:
                params.append(parameter("limit", "query", "integer"))
        result = {"default": {"$ref": "#/components/responses/ApiError"}}
        op = {
            "summary": summary,
            "x-implemented": False,
            "parameters": params,
            "security": []
            if path in {"/auth/session", "/auth/refresh"}
            else [{"bearer": []}],
            "responses": result,
        }
        # User mutations are retryable. Provider exchange and token rotation
        # have their own replay rules, still pending provider selection.
        if method in {"post", "patch", "delete"} and path not in {
            "/auth/session",
            "/auth/refresh",
        }:
            params.append(parameter("Idempotency-Key", "header"))
        if method == "post" and path in requests:
            body = (
                {"$ref": "#/components/schemas/SubmitTurn"}
                if path.endswith("/turns")
                else None
            )
            op["requestBody"] = {
                "required": True,
                "content": content(requests[path], body),
            }
        for code in codes.split("/"):
            result[code] = {"description": summary}
            if (method, path) in responses:
                result[code]["content"] = content({"success": responses[method, path]})
        if method == "post" and path.endswith("/turns"):
            result["202"]["headers"] = {"Location": {"schema": {"type": "string"}}}
            result["410"] = {
                "description": "Expired upload",
                "content": content(
                    {"expired": expired}, {"$ref": "#/components/schemas/ErrorEnvelope"}
                ),
            }
        schema["paths"].setdefault("/v1" + path, {})[method] = op
    return schema


if __name__ == "__main__":
    print(json.dumps(generate(), ensure_ascii=False, indent=2, sort_keys=True))
