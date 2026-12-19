#!/usr/bin/env python3
"""
Upload an Android App Bundle (.aab) to Google Play Console via the
Google Play Android Developer API v3 using a local Service Account JSON key.

Usage:
  python3 scripts/deploy_play.py --check
  python3 scripts/deploy_play.py \
      --aab app/build/outputs/bundle/release/app-release.aab \
      --tracks internal alpha \
      --notes-en "Bug fixes and stability improvements" \
      --notes-ru "Исправления ошибок и улучшение стабильности"
"""

import argparse
import base64
import json
import sys
import time
from pathlib import Path

import requests
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding

SCOPE = "https://www.googleapis.com/auth/androidpublisher"
API_BASE = "https://androidpublisher.googleapis.com/androidpublisher/v3"
UPLOAD_BASE = "https://androidpublisher.googleapis.com/upload/androidpublisher/v3"


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def get_access_token(sa_path: Path) -> str:
    sa = json.loads(sa_path.read_text(encoding="utf-8"))
    now = int(time.time())
    header = b64url(json.dumps({"alg": "RS256", "typ": "JWT"}, separators=(",", ":")).encode())
    payload = b64url(
        json.dumps(
            {
                "iss": sa["client_email"],
                "scope": SCOPE,
                "aud": sa["token_uri"],
                "iat": now,
                "exp": now + 3600,
            },
            separators=(",", ":"),
        ).encode()
    )
    signing_input = f"{header}.{payload}".encode("ascii")
    private_key = serialization.load_pem_private_key(sa["private_key"].encode("utf-8"), password=None)
    signature = private_key.sign(signing_input, padding.PKCS1v15(), hashes.SHA256())
    jwt_token = f"{header}.{payload}.{b64url(signature)}"

    resp = requests.post(
        sa["token_uri"],
        data={
            "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
            "assertion": jwt_token,
        },
        timeout=30,
    )
    if not resp.ok:
        raise RuntimeError(f"OAuth2 token request failed ({resp.status_code}): {resp.text}")
    return resp.json()["access_token"]


def api_headers(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def main() -> int:
    parser = argparse.ArgumentParser(description="Deploy DeskPad AAB to Google Play tracks")
    parser.add_argument("--package", default="me.kelstar.deskpad", help="Android applicationId")
    parser.add_argument(
        "--key",
        default="play-service-account.json",
        help="Path to Service Account JSON key (gitignored)",
    )
    parser.add_argument(
        "--aab",
        default="app/build/outputs/bundle/release/app-release.aab",
        help="Path to signed .aab file",
    )
    parser.add_argument(
        "--tracks",
        nargs="+",
        default=["internal"],
        help="Google Play tracks to update (e.g. internal alpha)",
    )
    parser.add_argument("--release-name", default="", help="Optional release name")
    parser.add_argument("--notes-en", default="", help="en-US release notes")
    parser.add_argument("--notes-ru", default="", help="ru-RU release notes")
    parser.add_argument("--check", action="store_true", help="Verify OAuth2 token & Play Console access only")
    args = parser.parse_args()

    key_path = Path(args.key)
    if not key_path.exists():
        print(f"ERROR: Service account key not found at {key_path}", file=sys.stderr)
        return 1

    token = get_access_token(key_path)
    print("OAuth2 access token acquired.")

    # Open a new edit transaction
    edit_resp = requests.post(
        f"{API_BASE}/applications/{args.package}/edits",
        headers=api_headers(token),
        json={},
        timeout=30,
    )
    if not edit_resp.ok:
        print(f"ERROR opening Play edit ({edit_resp.status_code}): {edit_resp.text}", file=sys.stderr)
        return 1

    edit_id = edit_resp.json()["id"]
    print(f"Opened Play edit: {edit_id}")

    if args.check:
        # Cleanly delete the empty test edit
        del_resp = requests.delete(
            f"{API_BASE}/applications/{args.package}/edits/{edit_id}",
            headers=api_headers(token),
            timeout=30,
        )
        print(f"Access verified! Cleaned up test edit (status={del_resp.status_code}).")
        return 0

    aab_path = Path(args.aab)
    if not aab_path.exists():
        print(f"ERROR: AAB file not found at {aab_path}", file=sys.stderr)
        return 1

    print(f"Uploading {aab_path} ({aab_path.stat().st_size / (1024 * 1024):.1f} MB)...")
    with aab_path.open("rb") as f:
        upload_headers = api_headers(token)
        upload_headers["Content-Type"] = "application/octet-stream"
        upload_resp = requests.post(
            f"{UPLOAD_BASE}/applications/{args.package}/edits/{edit_id}/bundles?uploadType=media",
            headers=upload_headers,
            data=f,
            timeout=300,
        )
    if not upload_resp.ok:
        print(f"ERROR uploading AAB ({upload_resp.status_code}): {upload_resp.text}", file=sys.stderr)
        return 1

    bundle_info = upload_resp.json()
    version_code = bundle_info["versionCode"]
    print(f"Uploaded bundle versionCode={version_code} (sha256={bundle_info.get('sha256', '')[:16]}...).")

    release_notes = []
    if args.notes_en:
        release_notes.append({"language": "en-US", "text": args.notes_en})
    if args.notes_ru:
        release_notes.append({"language": "ru-RU", "text": args.notes_ru})

    release_obj: dict = {
        "status": "completed",
        "versionCodes": [str(version_code)],
    }
    if args.release_name:
        release_obj["name"] = args.release_name
    if release_notes:
        release_obj["releaseNotes"] = release_notes

    for track in args.tracks:
        track_resp = requests.put(
            f"{API_BASE}/applications/{args.package}/edits/{edit_id}/tracks/{track}",
            headers=api_headers(token),
            json={"track": track, "releases": [release_obj]},
            timeout=30,
        )
        if not track_resp.ok:
            print(f"ERROR updating track '{track}' ({track_resp.status_code}): {track_resp.text}", file=sys.stderr)
            return 1
        print(f"Updated track '{track}' -> versionCode={version_code} (status=completed).")

    commit_resp = requests.post(
        f"{API_BASE}/applications/{args.package}/edits/{edit_id}:commit",
        headers=api_headers(token),
        timeout=60,
    )
    if not commit_resp.ok:
        print(f"ERROR committing edit ({commit_resp.status_code}): {commit_resp.text}", file=sys.stderr)
        return 1

    print(f"SUCCESS! Committed edit {edit_id} for {args.package} (versionCode={version_code}) on tracks: {', '.join(args.tracks)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
