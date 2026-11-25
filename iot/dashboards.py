"""Rewrites iot/dashboards/*.json from the default configurations of the running ThingsBoard's widget types.
bgm.json shows the customer user departments only; operations.json shows the tenant admin the phones' state and alarms,
never a health value.

Usage:
    python iot/dashboards.py
"""
from __future__ import annotations

import copy
import json
import os
import random
import sys
import uuid

from tb import HERE, Rest, load_config

NS = uuid.UUID("6f1f2c1e-5b7d-4a43-9c55-2a2d3b0c5a11")
COLORS = ["#1565c0", "#2e7d32", "#ef6c00", "#6a1b9a", "#00838f"]
DAY_MS = 86_400_000


def uid(*parts) -> str:
    return str(uuid.uuid5(NS, "/".join(parts)))


class Builder:
    def __init__(self, rest: Rest, name: str):
        self.rest = rest
        self.name = name
        self.widgets: dict = {}
        self.layout: dict = {}
        self.aliases: dict = {}
        self.random = random.Random(name)
        self._defaults: dict = {}

    def default(self, fqn: str) -> dict:
        if fqn not in self._defaults:
            d = self.rest.get("/api/widgetType", fqn=fqn)["descriptor"]
            self._defaults[fqn] = {"type": d["type"], "config": json.loads(d["defaultConfig"])}
        return copy.deepcopy(self._defaults[fqn])

    def alias(self, name: str, flt: dict) -> str:
        aid = uid(self.name, "alias", name)
        self.aliases[aid] = {"id": aid, "alias": name, "filter": dict(flt, resolveMultiple=True)}
        return aid

    def key(self, name: str, kind: str, label: str, color: str = "#1565c0", settings: dict | None = None, **extra) -> dict:
        k = {"name": name, "type": kind, "label": label, "color": color, "settings": settings or {}, "_hash": self.random.random(),
             "units": None, "decimals": None, "funcBody": None, "usePostProcessing": None, "postFuncBody": None}
        k.update(extra)
        return k

    def add(self, fqn: str, title: str, row: int, col: int, sx: int, sy: int, configure) -> None:
        d = self.default(fqn)
        config = d["config"]
        config["title"] = title
        config["showTitle"] = True
        configure(config)
        wid = uid(self.name, "widget", title)
        self.widgets[wid] = {"typeFullFqn": fqn, "type": d["type"], "sizeX": sx, "sizeY": sy, "config": config, "row": row, "col": col, "id": wid}
        self.layout[wid] = {"sizeX": sx, "sizeY": sy, "row": row, "col": col}

    def dashboard(self, title: str, description: str, days: int) -> dict:
        return {
            "title": title,
            "configuration": {
                "description": description,
                "widgets": self.widgets,
                "states": {"default": {"name": title, "root": True, "layouts": {"main": {
                    "widgets": self.layout,
                    "gridSettings": {"backgroundColor": "#eeeeee", "columns": 24, "margin": 10, "outerMargin": True, "backgroundSizeMode": "100%"},
                }}}},
                "entityAliases": self.aliases,
                "filters": {},
                "timewindow": timewindow_days(days),
                "settings": {"stateControllerId": "entity", "showTitle": True, "showDashboardsSelect": True, "showEntitiesSelect": True,
                             "showDashboardTimewindow": True, "showDashboardExport": True, "toolbarAlwaysOpen": True},
            },
        }


def timewindow_days(days: int) -> dict:
    return {"displayValue": "", "hideInterval": False, "selectedTab": 0,
            "realtime": {"realtimeType": 0, "timewindowMs": days * DAY_MS, "quickInterval": "CURRENT_DAY"},
            "aggregation": {"type": "NONE", "limit": 50000}}


def timewindow_today() -> dict:
    return {"displayValue": "", "hideInterval": False, "selectedTab": 0,
            "realtime": {"realtimeType": 1, "timewindowMs": DAY_MS, "quickInterval": "CURRENT_DAY", "interval": 3_600_000},
            "aggregation": {"type": "NONE", "limit": 50000}}


PERCENT = "return (typeof value === 'number' || (value !== null && value !== '' && !isNaN(value))) ? Math.round(Number(value) * 100) + ' %' : value;"
DATE = "return value ? new Date(Number(value)).toLocaleString() : '—';"


def cell(content: str | None = None) -> dict:
    return {"columnWidth": "0px", "useCellStyleFunction": False, "cellStyleFunction": "",
            "useCellContentFunction": content is not None, "cellContentFunction": content or ""}


def table(b: Builder, alias: str, columns: list[dict], title_of_entities: str):
    def configure(c):
        c["datasources"] = [{"type": "entity", "name": None, "entityAliasId": alias, "filterId": None, "dataKeys": columns}]
        c["settings"].update({"entitiesTitle": title_of_entities, "enableSelectColumnDisplay": False, "defaultSortOrder": "entityName",
                              "displayEntityName": False, "displayPagination": True, "defaultPageSize": 10})
    return configure


def chart(b: Builder, alias: str, key: str, bar: bool, timewindow: dict, post: str | None = None, units: str | None = None):
    def configure(c):
        template = c["datasources"][0]["dataKeys"][0]["settings"]
        settings = copy.deepcopy(template)
        settings["type"] = "bar" if bar else "line"
        k = b.key(key, "timeseries", "${entityName}", COLORS[0], settings, usePostProcessing=post is not None, postFuncBody=post)
        c["datasources"] = [{"type": "entity", "name": None, "entityAliasId": alias, "filterId": None, "dataKeys": [k]}]
        c["useDashboardTimewindow"] = False
        c["displayTimewindow"] = True
        c["timewindow"] = timewindow
        c["units"] = units
        c["decimals"] = 0
        c["noDataDisplayMessage"] = "No data (fewer than 5 participants, or nothing reported yet)"
        c["settings"]["dataZoom"] = False
        c["settings"]["legendConfig"] = {"direction": "row", "position": "bottom", "sortDataKeys": True, "showMin": False,
                                         "showMax": False, "showAvg": False, "showTotal": False, "showLatest": False}
    return configure


def alarms(b: Builder, alias: str, origin: str = "Department"):
    def configure(c):
        c["alarmSource"] = {"type": "entity", "name": None, "entityAliasId": alias, "filterId": None, "dataKeys": [
            b.key("createdTime", "alarm", "Created", settings=cell()),
            b.key("originator", "alarm", origin, settings=cell()),
            b.key("type", "alarm", "Type", settings=cell()),
            b.key("severity", "alarm", "Severity", settings=cell()),
            b.key("status", "alarm", "Status", settings=cell()),
        ]}
        c["alarmStatusList"] = []
        c["searchPropagatedAlarms"] = True
        c["useDashboardTimewindow"] = False
        c["timewindow"] = timewindow_days(7)
        c["settings"].update({"allowAssign": False, "enableSelection": False, "alarmsTitle": "Alarms"})
    return configure


def bgm(rest: Rest, config: dict) -> dict:
    b = Builder(rest, "bgm")
    departments = b.alias("Departments", {"type": "assetType", "assetTypes": [config["assetProfile"]], "assetNameFilter": ""})
    k = config["minGroupSize"]

    def intro(c):
        c["datasources"] = []
        c["settings"]["useMarkdownTextFunction"] = False
        c["settings"]["markdownTextPattern"] = (
            f"### {config['customer']['title']} — workplace health (BGM)\n"
            f"Departments only. A department is shown for a period only when **at least {k} employees** sent data in it; "
            "single persons are never visible. Values per person are averages. *Not medical advice.*"
        )
    b.add("system.cards.markdown_card", "About this dashboard", 0, 0, 24, 3, intro)
    b.add("system.cards.entities_table", "Departments today", 3, 0, 24, 7, table(b, departments, [
        b.key("name", "entityField", "Department", settings=cell()),
        b.key("participantsToday", "attribute", "Participants", settings=cell()),
        b.key("stepsPerPersonToday", "attribute", "Steps / person", settings=cell()),
        b.key("walkingMinPerPersonToday", "attribute", "Walking min / person", settings=cell()),
        b.key("sedentaryMinPerPersonToday", "attribute", "Sedentary min / person", settings=cell()),
        b.key("goalCompletionToday", "attribute", "Drinking goal reached", settings=cell(PERCENT)),
        b.key("responseRateToday", "attribute", "Reminder response", settings=cell(PERCENT)),
        b.key("notice", "attribute", "Note", settings=cell()),
    ], "Departments"))
    b.add("system.bar_chart", "Steps per person, last 7 days", 10, 0, 12, 6, chart(b, departments, "dStepsPP", True, timewindow_days(8)))
    b.add("system.bar_chart", "Sedentary minutes per person, last 7 days", 10, 12, 12, 6, chart(b, departments, "dSedentaryMinPP", True, timewindow_days(8), units="min"))
    b.add("system.line_chart", "Today per hour: sedentary minutes per person", 16, 0, 12, 6, chart(b, departments, "hSedentaryMinPP", False, timewindow_today(), units="min"))
    b.add("system.line_chart", "Drinking goal reached, last 7 days", 16, 12, 12, 6, chart(b, departments, "dGoalCompletion", False, timewindow_days(8), post="return value * 100;", units="%"))
    b.add("system.alarm_widgets.alarms_table", "Alarms", 22, 0, 24, 5, alarms(b, departments))
    return b.dashboard("BGM — departments", "Department aggregates for the company's health manager (StillAlive)", 8)


def operations(rest: Rest, config: dict) -> dict:
    b = Builder(rest, "operations")
    phones = b.alias("Phones", {"type": "deviceType", "deviceTypes": [config["deviceProfile"]], "deviceNameFilter": ""})
    departments = b.alias("Departments", {"type": "assetType", "assetTypes": [config["assetProfile"]], "assetNameFilter": ""})
    b.add("system.cards.entities_table", "Phones", 0, 0, 24, 9, table(b, phones, [
        b.key("name", "entityField", "Phone", settings=cell()),
        b.key("department", "attribute", "Department", settings=cell()),
        b.key("active", "attribute", "Online", settings=cell("return value === true || value === 'true' ? 'online' : 'offline';")),
        b.key("lastActivityTime", "attribute", "Last activity", settings=cell(DATE)),
        b.key("lastBucketTs", "attribute", "Newest bucket", settings=cell(DATE)),
        b.key("bucketsToday", "attribute", "Buckets today", settings=cell()),
        b.key("realm", "attribute", "Data", settings=cell()),
        b.key("client", "attribute", "Client", settings=cell()),
    ], "Phones"))
    b.add("system.alarm_widgets.alarms_table", "Phone alarms (safety check)", 9, 0, 12, 5, alarms(b, phones, "Phone"))
    b.add("system.alarm_widgets.alarms_table", "Department alarms", 9, 12, 12, 5, alarms(b, departments))
    return b.dashboard("Operations — phones", "Operator view: connectivity and data flow of the phones, no health values (StillAlive)", 1)


def main() -> int:
    config = load_config()
    rest = Rest(config["url"], config["tenant"]["admin"]["email"], config["tenant"]["admin"]["password"])
    os.makedirs(os.path.join(HERE, "dashboards"), exist_ok=True)
    for file, board in (("bgm.json", bgm(rest, config)), ("operations.json", operations(rest, config))):
        with open(os.path.join(HERE, "dashboards", file), "w", encoding="utf-8", newline="\n") as f:
            json.dump(board, f, indent=1, ensure_ascii=False)
            f.write("\n")
        print("wrote", file)
    return 0


if __name__ == "__main__":
    sys.exit(main())
