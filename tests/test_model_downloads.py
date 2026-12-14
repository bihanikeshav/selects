"""Model downloads use ordinary transfers unless the person picks another setting."""

import importlib

import pytest

import selects.ml


@pytest.mark.parametrize(("chosen", "used"), [(None, "1"), ("", "1"), ("0", "0"), ("1", "1")])
def test_transfer_setting(monkeypatch, chosen, used):
    # Set first, so that monkeypatch puts the old value back afterwards.
    monkeypatch.setenv("HF_HUB_DISABLE_XET", chosen or "")
    if chosen is None:
        monkeypatch.delenv("HF_HUB_DISABLE_XET")
    importlib.reload(selects.ml)
    assert selects.ml.environ["HF_HUB_DISABLE_XET"] == used
