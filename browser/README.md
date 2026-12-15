# autoskip-TV for the browser

A Chrome or Edge extension that clicks YouTube's **Skip** button when it appears, on any computer. It doesn't need the TV link: it watches the YouTube player in that browser.

Like the TV and phone versions, it only clicks Skip once YouTube offers it, at most 3 times per ad, 2 seconds apart. Unskippable ads still play. It recognises the English button label if YouTube renames the button's classes.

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
