"""Import generated inventory-change HTML reports into the portal as kind='change'.

One-shot importer: reads the four finalized local change reports (skips _PREVIEW),
parses their KPI strip into a summary JSON, and stores the page in report_pages.
Re-running is safe: filename is the primary key and save_page only overwrites when
the source file is newer.
"""
from datetime import datetime, timezone
from gzip import compress
from html import unescape
from pathlib import Path
import re

from store import SOURCE, connect, save_page

CHANGE_REPORTS = [
    ("Showmall", "Showmall/Showmall-库存变化-20261125.html", "change-Showmall-20261125.html", False),
    ("Showmall", "Showmall/Showmall-库存变化-20261126.html", "change-Showmall-20261126.html", True),
    ("Showmall", "Showmall/Showmall-库存变化-20261126_short.html", "change-Showmall-20261126-short.html", False),
    ("WellSize", "WellSize/WellSize-库存变化-20261125.html", "change-WellSize-20261125.html", True),
]

KPI = re.compile(r'<div class="kpi"><div class="v[^"]*">(.*?)</div>'
                 r'<div class="l">(.*?)</div></div>', re.S)
WINDOW = re.compile(r"(\d{2}-\d{2})\s*→\s*(\d{2}-\d{2})")
NET = re.compile(r"净变化\s*\(([-+]?\d+(?:\.\d+)?)%\)")


def parse_summary(path, is_primary):
    html = path.read_text(encoding="utf-8")
    window = WINDOW.search(html)
    cells = [(unescape(re.sub(r"<[^>]+>", "", value)).strip(),
              unescape(re.sub(r"<[^>]+>", "", label)).strip())
             for value, label in KPI.findall(html)]
    if not window or len(cells) < 5:
        raise ValueError(f"unexpected change report layout: {path}")
    net_value, net_label = cells[2]
    percent = NET.search(net_label)
    if not percent:
        raise ValueError(f"missing net-change percentage: {path}")
    base_value, _ = cells[0]
    end_value, _ = cells[1]
    down_up = re.split(r"/", cells[3][0])
    if len(down_up) != 2:
        raise ValueError(f"unexpected down/up KPI: {path}")
    summary = {
        "primary": is_primary,
        "baseDate": window.group(1),
        "endDate": window.group(2),
        "baseTotal": int(base_value.replace(",", "")),
        "endTotal": int(end_value.replace(",", "")),
        "net": int(net_value.replace(",", "").replace("+", "")),
        "pct": float(percent.group(1)),
        "down": int(down_up[0]),
        "up": int(down_up[1]),
        "newOutOfStock": int(cells[4][0].replace(",", "")),
    }
    return compress(html.encode("utf-8")), summary


def migrate(cursor):
    cursor.execute("ALTER TABLE report_pages MODIFY COLUMN "
                   "kind ENUM('brand','item','edition','keyword','change') NOT NULL")
    cursor.execute("""SELECT COUNT(*) FROM information_schema.COLUMNS
                      WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='report_pages'
                        AND COLUMN_NAME='summary'""")
    if not cursor.fetchone()[0]:
        cursor.execute("ALTER TABLE report_pages ADD COLUMN summary JSON NULL AFTER title")


def main():
    with connect(admin=True) as db, db.cursor() as cursor:
        migrate(cursor)
        db.commit()
        slug_map = {}
        for brand, source, filename, is_primary in CHANGE_REPORTS:
            path = SOURCE / source
            if not path.is_file():
                raise FileNotFoundError(path)
            if "_PREVIEW" in filename:
                raise ValueError("preview reports are not importable")
            payload, summary = parse_summary(path, is_primary)
            updated = datetime.fromtimestamp(path.stat().st_mtime, timezone.utc).replace(tzinfo=None)
            cursor.execute("SELECT slug FROM brands WHERE LOWER(name)=LOWER(%s)", (brand,))
            row = cursor.fetchone()
            if not row:
                raise RuntimeError(f"brand not registered: {brand}")
            slug = slug_map.setdefault(brand, row[0])
            save_page(cursor, slug, filename, "change", payload, updated, summary)
            print(f"{brand}: {filename} -> "
                  f"{summary['baseDate']}={summary['baseTotal']:,} "
                  f"{summary['endDate']}={summary['endTotal']:,} "
                  f"net={summary['net']} pct={summary['pct']}% primary={summary['primary']}")
        db.commit()
        cursor.execute("SELECT COUNT(*) FROM report_pages WHERE kind='change'")
        print("change pages in DB:", cursor.fetchone()[0])


if __name__ == "__main__":
    main()
