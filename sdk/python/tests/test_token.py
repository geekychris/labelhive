"""Bearer token handling of the LabelHive client (no server: httpx.MockTransport)."""
import httpx
import pytest

from labelhive.client import LabelHive, LabelHiveError


def make(status=200, body=None, **kw):
    seen = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return httpx.Response(status, json=body if body is not None else [])

    hive = LabelHive("http://example.test", **kw)
    hive._client = httpx.Client(transport=httpx.MockTransport(handler), headers=hive._client.headers)
    return hive, seen


def test_explicit_token_is_sent_as_bearer(monkeypatch):
    monkeypatch.delenv("LABELHIVE_TOKEN", raising=False)
    hive, seen = make(token="lh_x")
    hive.list_templates()
    assert seen[0].headers["Authorization"] == "Bearer lh_x"


def test_env_token_is_used_and_explicit_wins(monkeypatch):
    monkeypatch.setenv("LABELHIVE_TOKEN", "lh_env")
    hive, seen = make()
    hive.list_templates()
    assert seen[0].headers["Authorization"] == "Bearer lh_env"
    hive, seen = make(token="lh_arg")
    hive.list_templates()
    assert seen[0].headers["Authorization"] == "Bearer lh_arg"


def test_no_token_sends_no_authorization(monkeypatch):
    monkeypatch.delenv("LABELHIVE_TOKEN", raising=False)
    hive, seen = make()
    hive.list_templates()
    assert "Authorization" not in seen[0].headers


@pytest.mark.parametrize("status", [401, 403])
def test_auth_failures_raise_with_status_and_body(monkeypatch, status):
    monkeypatch.delenv("LABELHIVE_TOKEN", raising=False)
    hive, _ = make(status=status, body={"error": "nope"}, token="lh_x")
    with pytest.raises(LabelHiveError) as e:
        hive.list_templates()
    assert e.value.status == status
    assert "nope" in e.value.body
