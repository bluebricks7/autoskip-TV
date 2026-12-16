# autoskip-TV for the browser

A Chrome or Edge extension that clicks YouTube's **Skip** button when it appears, on any computer. It doesn't need the TV link: it watches the YouTube player in that browser.

YouTube ignores clicks made by page code, so the extension sends a real mouse click through Chrome's debugger interface. Two things you'll see because of that:

- When you install it, Chrome warns that it can **read and change all your data on all websites**. That's what Chrome says for any extension with debugger access. It only acts on youtube.com.
- Each time it skips, Chrome shows a bar for a moment: **"autoskip-TV started debugging this browser"**. It closes again right after the click. Don't press Cancel on it, or that click won't happen.

It only clicks when the middle of the Skip button is visible, so it never clicks something else that's on top.

Like the TV and phone versions, it only clicks Skip once YouTube offers it, at most 3 times per ad, 2 seconds apart. Unskippable ads still play. If YouTube renames the button's classes, it still finds a button with "skip" in its class name, or one labelled Skip in about 20 languages.

## Install (Chrome or Edge)

1. Download this branch: on GitHub, switch to the `browser-extension` branch, then **Code > Download ZIP**, and extract it.
2. Open `chrome://extensions` (Edge: `edge://extensions`) and turn on **Developer mode**.
3. Click **Load unpacked** and choose the `browser` folder from the extracted files.
4. Pin the extension from the puzzle-piece menu if you want to see its on/off switch and the count of skipped ads.

Keep the folder where it is: the browser runs the extension from it. To update, replace the folder's files and click the reload arrow on the extension's card.

## Test

```bash
cd browser
npm install
npm test
```
