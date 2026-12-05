"""Upload Passload's French product screenshots via App Store Connect."""

import base64
import json
import os
import sys
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature


APP_ID = "6843316920"
BUNDLE_ID = "site.aymen.passload"
VERSION = "1.0.0"
LOCALE = "fr-FR"
SCREENSHOT_TYPE = "APP_SCREENSHOT"
PLACEMENT_GROUP = "IPHONE_DYNAMIC_ISLAND_LARGE_PROFILE"
IMAGE_TYPE = "appAssetLibraryImages"
PLACEMENT_TYPE = "appAssetLibraryPlacements"
LOCALIZATION_TYPE = "appStoreVersionLocalizations"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


opener = build_opener(NoRedirect())


def encoded(value):
    return base64.urlsafe_b64encode(value).rstrip(b"=")


def make_token():
    value = os.environ["APP_STORE_CONNECT_PRIVATE_KEY"].strip().replace("\\n", "\n")
    if value.startswith("@file:"):
        value = Path(value.removeprefix("@file:")).read_text().strip()
    key_bytes = value.encode()
    if not value.startswith("-----BEGIN "):
        key_bytes = base64.b64decode("".join(value.split()), validate=True)
    key = serialization.load_pem_private_key(key_bytes, password=None)
    now = int(time.time())
    header = {"alg": "ES256", "kid": os.environ["APP_STORE_CONNECT_KEY_IDENTIFIER"], "typ": "JWT"}
    claims = {"iss": os.environ["APP_STORE_CONNECT_ISSUER_ID"], "iat": now,
              "exp": now + 900, "aud": "appstoreconnect-v1"}
    message = b".".join(encoded(json.dumps(part).encode()) for part in (header, claims))
    r, s = decode_dss_signature(key.sign(message, ec.ECDSA(hashes.SHA256())))
    signature = r.to_bytes(32, "big") + s.to_bytes(32, "big")
    return (message + b"." + encoded(signature)).decode("ascii")


def api(token, path, *, method="GET", data=None, query=None):
    url = "https://api.appstoreconnect.apple.com/v1/" + path
    if query:
        url += "?" + urlencode(query)
    headers = {"Authorization": f"Bearer {token}", "Accept": "application/json"}
    body = None
    if data is not None:
        headers["Content-Type"] = "application/json"
        body = json.dumps({"data": data}).encode()
    request = Request(url, method=method, headers=headers, data=body)
    try:
        with opener.open(request, timeout=30) as response:
            return json.load(response)["data"]
    except HTTPError as error:
        errors = json.load(error).get("errors", [])
        detail = "; ".join(f"{item.get('code')}: {item.get('detail') or item.get('title')}" for item in errors)
        raise RuntimeError(f"App Store Connect {method} {path}: HTTP {error.code} {detail}") from None


def relation(resource_type, resource_id):
    return {"data": {"type": resource_type, "id": resource_id}}


def app_store_localization(token):
    app = api(token, f"apps/{APP_ID}")
    if app["attributes"]["bundleId"] != BUNDLE_ID:
        raise RuntimeError("The App Store record does not match Passload.")
    versions = api(token, f"apps/{APP_ID}/appStoreVersions",
                   query={"filter[platform]": "IOS", "filter[versionString]": VERSION})
    [version] = versions
    localizations = api(token, f"appStoreVersions/{version['id']}/appStoreVersionLocalizations")
    [localization] = [item for item in localizations if item["attributes"]["locale"] == LOCALE]
    return localization["id"]


def screenshot_image(token, library_id, path, known_images):
    contents = path.read_bytes()
    image = known_images.get(path.name)
    if image is None:
        image = api(token, IMAGE_TYPE, method="POST", data={
            "type": IMAGE_TYPE,
            "attributes": {"fileName": path.name, "fileSize": len(contents),
                           "category": "APP_SCREENSHOTS_AND_PREVIEWS"},
            "relationships": {"assetLibrary": relation("appAssetLibraries", library_id)},
        })
    image_path = f"{IMAGE_TYPE}/{image['id']}"
    if image["attributes"]["state"] == "AWAITING_UPLOAD":
        image = api(token, image_path)
        for operation in image["attributes"]["uploadOperations"]:
            url = urlsplit(operation["url"])
            if url.scheme != "https" or not (url.hostname or "").endswith(".apple.com"):
                raise RuntimeError("Apple returned an unexpected screenshot upload host.")
            start = operation["offset"]
            end = start + operation["length"]
            headers = {header["name"]: header["value"] for header in operation["requestHeaders"]}
            with opener.open(Request(url.geturl(), method=operation["method"],
                                     data=contents[start:end], headers=headers), timeout=45):
                pass
        image = api(token, image_path, method="PATCH", data={
            "type": IMAGE_TYPE, "id": image["id"], "attributes": {"uploaded": True},
        })
    return image["id"]


def main(paths):
    if not paths:
        raise RuntimeError("Provide the Passload iPhone screenshots.")
    token = make_token()
    localization_id = app_store_localization(token)
    library_id = api(token, f"apps/{APP_ID}/assetLibrary")["id"]
    reference = api(token, "appAssetLibraryRefData", query={"filter[placementTypes]": SCREENSHOT_TYPE})
    [catalog] = reference
    [screenshot] = [item for item in catalog["attributes"]["placementTypes"]
                    if item["placementTypeId"] == SCREENSHOT_TYPE]
    [mapping] = [item for item in screenshot["specMappings"] if item["placementGroupId"] == PLACEMENT_GROUP]
    supported_specs = set(mapping["specs"])
    images = api(token, f"appAssetLibraries/{library_id}/images", query={"limit": 200})
    known_images = {item["attributes"]["fileName"]: item for item in images}
    images_to_place = [(path.name, screenshot_image(token, library_id, path, known_images)) for path in paths]

    placement_path = f"{LOCALIZATION_TYPE}/{localization_id}/placements"
    existing = api(token, placement_path, query={"filter[placementType]": SCREENSHOT_TYPE,
                   "filter[placementGroup]": PLACEMENT_GROUP, "include": "image"})
    existing_ids = {item["relationships"]["image"]["data"]["id"] for item in existing}
    for filename, image_id in images_to_place:
        for _ in range(24):
            image = api(token, f"{IMAGE_TYPE}/{image_id}")
            state = image["attributes"]["state"]
            if state not in {"AWAITING_UPLOAD", "UPLOAD_COMPLETE"}:
                break
            time.sleep(5)
        if state not in {"PREPARE_FOR_SUBMISSION", "APPROVED"}:
            raise RuntimeError(f"{filename}: Apple image state {state}: {image['attributes'].get('stateDetails')}")
        if image["attributes"]["specId"] not in supported_specs:
            raise RuntimeError(f"{filename}: this iPhone screenshot size does not match {PLACEMENT_GROUP}.")
        if image_id not in existing_ids:
            api(token, PLACEMENT_TYPE, method="POST", data={
                "type": PLACEMENT_TYPE,
                "attributes": {"placementType": SCREENSHOT_TYPE, "placementGroup": PLACEMENT_GROUP},
                "relationships": {"image": relation(IMAGE_TYPE, image_id),
                                  "appStoreVersionLocalization": relation(LOCALIZATION_TYPE, localization_id)},
            })
        print(f"{filename}: attached to Passload {VERSION} ({LOCALE})", flush=True)


if __name__ == "__main__":
    main(sorted(Path(path) for path in sys.argv[1:]))
