"""On-device models. Everything that downloads them lives in this package."""

from os import environ

# The chunked "Xet" transfer sometimes stalls for good, so ask for ordinary downloads
# unless the person chose otherwise. Must come before any huggingface_hub import.
if not environ.get("HF_HUB_DISABLE_XET"):
    environ["HF_HUB_DISABLE_XET"] = "1"
