"""Bearer token handling of the LabelHive client (no server: httpx.MockTransport)."""
import secrets

import httpx
import pytest

from labelhive.client import LabelHive, LabelHiveError


def fake():
    return "lh_" + secrets.token_hex(8)


@pytest.fixture(autouse=True)
def clean_env(monkeypatch):
    monkeypatch.delenv("LABELHIVE_API_KEY", raising=False)
    monkeypatch.delenv("LABELHIVE_TOKEN", raising=False)


def make(status=200, body=None, **kw):
    seen = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return httpx.Response(status, json=body if body is not None else [])

    hive = LabelHive("http://example.test", **kw)
    hive._client = httpx.Client(transport=httpx.MockTransport(handler), headers=hive._client.headers)
    return hive, seen


def test_explicit_token_is_sent_as_bearer():
    value = fake()
    hive, seen = make(token=value)
    hive.list_templates()
    assert seen[0].headers["Authorization"] == f"Bearer {value}"


def test_env_token_is_used_and_explicit_wins(monkeypatch):
    env, arg = fake(), fake()
    monkeypatch.setenv("LABELHIVE_API_KEY", env)
    hive, seen = make()
    hive.list_templates()
    assert seen[0].headers["Authorization"] == f"Bearer {env}"
    hive, seen = make(token=arg)
    hive.list_templates()
    assert seen[0].headers["Authorization"] == f"Bearer {arg}"


def test_api_key_wins_over_legacy_token_env(monkeypatch):
    key, legacy = fake(), fake()
    monkeypatch.setenv("LABELHIVE_TOKEN", legacy)
    hive, seen = make()
    hive.list_templates()
    assert seen[0].headers["Authorization"] == f"Bearer {legacy}"
    monkeypatch.setenv("LABELHIVE_API_KEY", key)
    hive, seen = make()
    hive.list_templates()
    assert seen[0].headers["Authorization"] == f"Bearer {key}"


def test_no_token_sends_no_authorization():
    hive, seen = make()
    hive.list_templates()
    assert "Authorization" not in seen[0].headers


@pytest.mark.parametrize("status", [401, 403])
def test_auth_failures_raise_with_status_and_body(status):
    hive, _ = make(status=status, body={"error": "nope"}, token=fake())
    with pytest.raises(LabelHiveError) as e:
        hive.list_templates()
    assert e.value.status == status
    assert "nope" in e.value.body
