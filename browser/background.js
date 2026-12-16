// Sends a real mouse click to a YouTube tab, at the point skip.js found the Skip button.
// YouTube ignores clicks made by page code. Chrome's debugger interface makes a click the
// page can't tell from yours. While it's attached, Chrome shows a bar saying
// "autoskip-TV started debugging this browser"; it's detached again right after the click.

const busy = new Set()

chrome.runtime.onMessage.addListener((message, sender, reply) => {
  const tab = sender.tab
  if (message?.type !== 'skip' || !tab?.id || !/^https:\/\/www\.youtube\.com\//.test(tab.url || '')) return
  if (sender.frameId !== 0) return // only the page itself, not frames inside it
  if (!Number.isFinite(message.x) || !Number.isFinite(message.y)) return
  click(tab.id, message.x, message.y).then(
    () => reply({ ok: true }),
    error => reply({ ok: false, error: String(error?.message || error) }),
  )
  return true // the reply comes later
})

async function click(tabId, x, y) {
  if (busy.has(tabId)) throw new Error('already clicking')
  busy.add(tabId)
  const target = { tabId }
  try {
    // skip.js measures in page pixels; the click is in screen pixels of the page, which differ when zoomed.
    const zoom = await chrome.tabs.getZoom(tabId)
    const at = { x: x * zoom, y: y * zoom }
    await chrome.debugger.attach(target, '1.3')
    try {
      await chrome.debugger.sendCommand(target, 'Input.dispatchMouseEvent', { type: 'mouseMoved', ...at })
      for (const type of ['mousePressed', 'mouseReleased']) {
        await chrome.debugger.sendCommand(target, 'Input.dispatchMouseEvent', {
          type,
          ...at,
          button: 'left',
          buttons: type === 'mousePressed' ? 1 : 0,
          clickCount: 1,
        })
      }
    } finally {
      await chrome.debugger.detach(target).catch(() => {})
    }
  } finally {
    busy.delete(tabId)
  }
}
