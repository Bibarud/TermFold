from pathlib import Path
from playwright.sync_api import sync_playwright

# The WebView injects this literal verbatim. Exercise the shipped helper, not a test copy.
source=Path("app/src/main/java/com/termfold/app/preview/BrowserDriver.kt").read_text(encoding="utf8")
helper=source.split('val HELPER = """')[1].split('""".trimIndent()')[0]
with sync_playwright() as pw:
    browser=pw.chromium.launch()
    page=browser.new_page(viewport={"width":480,"height":320})
    page.set_content("""
        <span id="first">Ship</span> <span id="second">today</span>
        <button aria-label="incorrect" aria-labelledby="first second">OK</button>
        <button data-tf-ref="1">Edit</button><button>Edit</button>
        <div inert><button>Invisible</button></div>
        <div style="opacity:0"><button>Hidden</button></div>
        <input type="password" value="do-not-print">
        <input readonly value="original">
        <input id="field" value="old"><input type="checkbox" checked>
        <button style="position:absolute;left:900px">Outside</button>
        <div id="list"></div>
    """)
    page.evaluate(helper)
    def run(code):
        return page.evaluate("window.__tf."+code)
    rows=run('snapshot()')["items"]
    assert rows[0]["name"]=="Ship today" and len({r["ref"] for r in rows})==len(rows)
    assert "do-not-print" not in str(rows) and "Invisible" not in str(rows) and "Hidden" not in str(rows)
    assert not rows[-1]["visible"]
    assert 'error' in run('point({text:"Edit"})')
    assert 'error' in run('fill({selector:"[readonly]",text:"new"})')
    assert run('fill({selector:"#field",text:"new"})')["value"]=="new"
    assert run('state({selector:"[type=checkbox]"})')["checked"]
    page.evaluate("document.querySelector('button').remove()")
    assert 'error' in run('point({ref:1})')
    page.evaluate("""document.querySelector('#list').innerHTML=Array.from({length:500},(_,i)=>'<div><button>Row '+i+'</button></div>').join('');window.scrollTo(0,document.body.scrollHeight)""")
    last=run('snapshot({scope:{selector:"#list"}})')["items"]
    assert len(last)==500 and last[-1]["visible"] and not last[0]["visible"]
    assert run("point({ref:%s})"%last[-1]["ref"])["name"]=="Row 499"
    assert run("snapshot()")["items"][-1]["ref"]==last[-1]["ref"]
    print("Browser helper passed")
    browser.close()
