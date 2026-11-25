"""Sets up ThingsBoard idempotently: tenant, users, rule chains, profiles, departments, phones and dashboards.
The tenant admin (service operator) sees phones; the customer user (health manager) only department assets and the
BGM dashboard.

Usage:
    python iot/setup.py
"""
from __future__ import annotations

import glob
import json
import os
import sys
import urllib.parse

from tb import HERE, Rest, TbError, load_config, token_of


def log(msg: str) -> None:
    print(msg, flush=True)


def ensure_user(admin: Rest, user: dict, authority: str, tenant_id: str | None = None, customer_id: str | None = None) -> dict:
    """Creates and activates a user with a password (no e-mail involved); the UI language is English."""
    found = None
    path = f"/api/tenant/{tenant_id}/users" if authority == "TENANT_ADMIN" else f"/api/customer/{customer_id}/users"
    for u in admin.page(path, textSearch=user["email"]):
        if u["email"] == user["email"]:
            found = u
    if found is None:
        body = {"email": user["email"], "authority": authority, "firstName": user.get("firstName"), "lastName": user.get("lastName")}
        if tenant_id:
            body["tenantId"] = {"id": tenant_id, "entityType": "TENANT"}
        if customer_id:
            body["customerId"] = {"id": customer_id, "entityType": "CUSTOMER"}
        body["additionalInfo"] = {"lang": "en_US"}
        found = admin.post("/api/user", body, sendActivationMail="false")
        log(f"  user {user['email']} created")
    try:
        link = admin.get(f"/api/user/{found['id']['id']}/activationLink")
    except TbError as e:
        if e.status in (400, 404):
            return found
        raise
    token = urllib.parse.parse_qs(urllib.parse.urlparse(str(link).strip('"')).query)["activateToken"][0]
    admin.post("/api/noauth/activate", {"activateToken": token, "password": user["password"]}, sendActivationMail="false")
    log(f"  user {user['email']} activated")
    return found


def install_safety_alarm(op: Rest) -> None:
    """Adds the safety alarm branch (rulechains/safety_alarm_nodes.json) to the Root Rule Chain, once."""
    with open(os.path.join(HERE, "rulechains", "safety_alarm_nodes.json"), encoding="utf-8") as f:
        fragment = json.load(f)
    root = next(r for r in op.page("/api/ruleChains", textSearch="Root") if r.get("root"))
    md = op.get(f"/api/ruleChain/{root['id']['id']}/metadata")
    names = [n["name"] for n in md["nodes"]]
    if fragment["nodes"][0]["name"] in names:
        return
    base = len(md["nodes"])
    md["nodes"] += [dict(n) for n in fragment["nodes"]]
    index = {n["name"]: i for i, n in enumerate(md["nodes"])}
    md["connections"].append({"fromIndex": index[fragment["from"]], "toIndex": base, "type": fragment["relation"]})
    md["connections"] += [{"fromIndex": index[c["from"]], "toIndex": index[c["to"]], "type": c["type"]} for c in fragment["connections"]]
    op.post("/api/ruleChain/metadata", md)
    log("root rule chain: safety alarm branch added")


def find_named(items: list, name: str, key: str = "name"):
    return next((x for x in items if x.get(key) == name), None)


def main() -> int:
    config = load_config()
    url = config["url"]

    sys_admin = Rest(url, config["sysadmin"]["email"], config["sysadmin"]["password"])
    tenant = find_named(sys_admin.page("/api/tenantInfos", textSearch=config["tenant"]["title"]), config["tenant"]["title"], "title")
    if tenant is None:
        tenant = sys_admin.post("/api/tenant", {"title": config["tenant"]["title"]})
        log(f"tenant {tenant['title']} created")
    tenant_id = tenant["id"]["id"]
    ensure_user(sys_admin, config["tenant"]["admin"], "TENANT_ADMIN", tenant_id=tenant_id)

    op = Rest(url, config["tenant"]["admin"]["email"], config["tenant"]["admin"]["password"])
    me = op.get("/api/auth/user")
    if (me.get("additionalInfo") or {}).get("lang") != "en_US":
        me["additionalInfo"] = dict(me.get("additionalInfo") or {}, lang="en_US")
        op.post("/api/user", me, sendActivationMail="false")

    profile = find_named(op.page("/api/deviceProfileInfos", textSearch=config["deviceProfile"]), config["deviceProfile"])
    if profile is None:
        profile = op.post("/api/deviceProfile", {
            "name": config["deviceProfile"], "type": "DEFAULT", "transportType": "DEFAULT", "provisionType": "DISABLED",
            "description": "A phone with StillAlive and the company dashboard export (MQTT, aggregates only)",
            "profileData": {
                "configuration": {"type": "DEFAULT"},
                "transportConfiguration": {"type": "DEFAULT"},
                "provisionConfiguration": {"type": "DISABLED"},
            },
        })
        log(f"device profile {config['deviceProfile']} created")
    profile_id = profile["id"]["id"]

    with open(os.path.join(HERE, "rulechains", "department_alarms.json"), encoding="utf-8") as f:
        chain_export = json.load(f)
    chain = find_named(op.page("/api/ruleChains", textSearch=chain_export["ruleChain"]["name"]), chain_export["ruleChain"]["name"])
    if chain is None:
        chain = op.post("/api/ruleChain", chain_export["ruleChain"])
        log(f"rule chain {chain['name']} created")
    metadata = dict(chain_export["metadata"], ruleChainId=chain["id"])
    op.post("/api/ruleChain/metadata", metadata)
    chain_id = chain["id"]["id"]

    install_safety_alarm(op)

    asset_profile = find_named(op.page("/api/assetProfileInfos", textSearch=config["assetProfile"]), config["assetProfile"])
    if asset_profile is None:
        asset_profile = op.post("/api/assetProfile", {
            "name": config["assetProfile"], "description": "A department of the company: aggregates only (k = 5)",
            "defaultRuleChainId": {"id": chain_id, "entityType": "RULE_CHAIN"},
        })
        log(f"asset profile {config['assetProfile']} created")
    else:
        full = op.get(f"/api/assetProfile/{asset_profile['id']['id']}")
        if (full.get("defaultRuleChainId") or {}).get("id") != chain_id:
            full["defaultRuleChainId"] = {"id": chain_id, "entityType": "RULE_CHAIN"}
            op.post("/api/assetProfile", full)
    asset_profile_id = asset_profile["id"]["id"]

    customer = find_named(op.page("/api/customers", textSearch=config["customer"]["title"]), config["customer"]["title"], "title")
    if customer is None:
        customer = op.post("/api/customer", {"title": config["customer"]["title"]})
        log(f"customer {customer['title']} created")
    customer_id = customer["id"]["id"]
    manager = ensure_user(op, config["customer"]["user"], "CUSTOMER_USER", tenant_id=tenant_id, customer_id=customer_id)

    for dept in config["departments"]:
        try:
            asset = op.get("/api/tenant/assets", assetName=dept["name"])
        except TbError as e:
            if e.status != 404:
                raise
            asset = op.post("/api/asset", {"name": dept["name"], "type": config["assetProfile"], "assetProfileId": {"id": asset_profile_id, "entityType": "ASSET_PROFILE"}})
            log(f"department {dept['name']} created")
        aid = asset["id"]["id"]
        if (asset.get("customerId") or {}).get("id") != customer_id:
            op.post(f"/api/customer/{customer_id}/asset/{aid}")
        op.post(f"/api/plugins/telemetry/ASSET/{aid}/attributes/SERVER_SCOPE", {
            "sedentaryAlarmMinPP": config["sedentaryAlarmMinPerPerson"], "minGroupSize": config["minGroupSize"],
        })
        for code in dept["devices"]:
            token = token_of(config, code)
            try:
                device = op.get("/api/tenant/devices", deviceName=code)
            except TbError as e:
                if e.status != 404:
                    raise
                device = op.post("/api/device", {"name": code, "type": config["deviceProfile"], "deviceProfileId": {"id": profile_id, "entityType": "DEVICE_PROFILE"}}, accessToken=token)
                log(f"  phone {code} created")
            creds = op.get(f"/api/device/{device['id']['id']}/credentials")
            if creds.get("credentialsId") != token:
                creds["credentialsId"] = token
                op.post("/api/device/credentials", creds)
            op.post(f"/api/plugins/telemetry/DEVICE/{device['id']['id']}/attributes/SERVER_SCOPE", {"department": dept["name"]})

    dashboards = {}
    for path in sorted(glob.glob(os.path.join(HERE, "dashboards", "*.json"))):
        with open(path, encoding="utf-8") as f:
            board = json.load(f)
        existing = find_named(op.page("/api/tenant/dashboards", textSearch=board["title"]), board["title"], "title")
        if existing is not None:
            current = op.get(f"/api/dashboard/{existing['id']['id']}")
            board["id"], board["version"] = current["id"], current.get("version")
        board.pop("assignedCustomers", None)
        saved = op.post("/api/dashboard", board)
        dashboards[os.path.basename(path)] = saved["id"]["id"]
        log(f"dashboard {board['title']} imported")
    bgm_id = dashboards.get("bgm.json")
    if bgm_id:
        op.post(f"/api/customer/{customer_id}/dashboard/{bgm_id}")
        user = op.get(f"/api/user/{manager['id']['id']}")
        info = user.get("additionalInfo") or {}
        info.update({"lang": "en_US", "defaultDashboardId": bgm_id, "defaultDashboardFullscreen": False, "homeDashboardId": bgm_id, "homeDashboardHideToolbar": False})
        user["additionalInfo"] = info
        op.post("/api/user", user, sendActivationMail="false")

    log("")
    log(f"ThingsBoard: {url}")
    log(f"  operator (tenant admin): {config['tenant']['admin']['email']} / {config['tenant']['admin']['password']}")
    log(f"  health manager (customer user): {config['customer']['user']['email']} / {config['customer']['user']['password']}")
    log(f"  app: server 10.0.2.2 (emulator), port {config['mqtt']['port']}, token {token_of(config, 'P1')} (P1), demo token {token_of(config, config['demoDevice'])}, department Office")
    return 0


if __name__ == "__main__":
    sys.exit(main())
