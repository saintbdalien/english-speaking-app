from enum import StrEnum

import psycopg
from fastapi import FastAPI, Response
from pydantic import BaseModel

from .config import Settings
from .http import install


class Status(StrEnum):
    OK = "ok"
    UNAVAILABLE = "unavailable"


class Probe(BaseModel):
    status: Status


def create_app(settings: Settings) -> FastAPI:
    app = FastAPI(
        title="English Speaking App",
        version="1.0.0-draft",
        description="Operational endpoints",
    )

    @app.get("/health")
    def health() -> Probe:
        return Probe(status=Status.OK)

    @app.get("/ready", responses={503: {"model": Probe}})
    def ready(response: Response) -> Probe:
        try:
            with psycopg.connect(
                settings.database_url,
                connect_timeout=2,
                options="-c statement_timeout=1500",
            ) as conn:
                conn.execute(
                    """SELECT jobs.status, jobs.available_at, turns.phase, flashcards.version, reviews.grade
                    FROM jobs JOIN turns ON turns.id=jobs.turn_id
                    LEFT JOIN flashcards ON flashcards.learner=turns.learner
                    LEFT JOIN reviews ON reviews.card_id=flashcards.id LIMIT 0"""
                )
        except psycopg.Error:
            response.status_code = 503
            return Probe(status=Status.UNAVAILABLE)
        return Probe(status=Status.OK)

    install(app, settings)
    return app


def factory() -> FastAPI:
    return create_app(Settings.load())
