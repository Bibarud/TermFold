---
name: termfold-browser
description: Use TermFold's built-in browser to open, look at, click through and test web pages — local dev servers (localhost), HTML files in the project, or any site. Use it after building or changing anything that renders in a browser, to check it really works, to reproduce a UI bug, or when the user asks to see, test or screenshot a page.
---

# TermFold browser

Use browser_* MCP tools or `termfold-browser` in the guest. Actions are visible to the user.
Open a URL, local port or project file. Use `snapshot` for visible controls, `snapshot --find "label"`
for a target anywhere, or `--scope "#panel"`. Numbers identify controls on the current page.
Use `click 12` or `fill 15 "text" --submit`. Check results with `snapshot --changed`
(+ new, ~ updated, - removed), `console --errors` or `network --failed`. Refresh refs after navigation.
For layout checks use `viewport phone` and `screenshot --if-changed`. Use `--help` for other commands.

## Rules

- For testing, use obvious test values, not real card numbers or personal data.
- You may type a password the user gives you. When it is for a real website, tell the user it
  passed through you (the AI) and recommend they change it after this session.
- Do not try to solve CAPTCHAs.
- If a command says the user paused agent control, stop and ask them.
- Screenshots are of the visible area; scroll to see more.
