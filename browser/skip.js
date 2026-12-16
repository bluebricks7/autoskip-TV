// autoskip-TV for the browser: clicks YouTube's Skip button when it appears.
// It only clicks a Skip button YouTube itself shows, so unskippable ads still play.
// Same rules as the TV and phone versions: at most 3 clicks per ad, at least 2 seconds apart.
//
// YouTube ignores clicks made by page code, so the click itself is a real mouse click sent by
// background.js. This script finds the button and makes sure the click would land on it.
//
// Runs as a content script on youtube.com. The functions are also exported for tests (Node).

const Autoskip = (() => {
  // Class names YouTube has used for the Skip button. It renames them now and then.
  const SKIP_SELECTORS = [
    '.ytp-skip-ad-button',
    '.ytp-ad-skip-button',
    '.ytp-ad-skip-button-modern',
    '.ytp-ad-skip-button-slot button',
  ]
  // If YouTube renames the classes again: a button in the ad area labelled just "Skip" or "Skip ad(s)".
  const AD_AREA = '.video-ads, .ytp-ad-module, .ytp-ad-player-overlay-layout'
  const SKIP_LABEL = /^skip( ads?)?$/i

  function isShown(el) {
    if (!el || el.disabled) return false
    if (!el.getClientRects().length) return false // display: none, or not in the page
    const view = el.ownerDocument.defaultView
    const style = view ? view.getComputedStyle(el) : null
    return !style || (style.visibility !== 'hidden' && style.opacity !== '0')
  }

  function label(el) {
    return (el.getAttribute('aria-label') || el.textContent || '').replace(/\s+/g, ' ').trim()
  }

  function player(doc) {
    return doc.querySelector('#movie_player') || doc.querySelector('.html5-video-player')
  }

  /** True while YouTube's player is showing an ad. */
  function adShowing(doc) {
    const p = player(doc)
    return !!p && p.classList.contains('ad-showing')
  }

  /** The Skip button, if YouTube is showing one that can be clicked now. */
  function findSkipButton(doc) {
    const p = player(doc)
    if (!p || !p.classList.contains('ad-showing')) return null
    for (const el of p.querySelectorAll(SKIP_SELECTORS.join(','))) {
      if (isShown(el)) return el
    }
    for (const area of p.querySelectorAll(AD_AREA)) {
      for (const el of area.querySelectorAll('button, [role="button"]')) {
        if (SKIP_LABEL.test(label(el)) && isShown(el)) return el
      }
    }
    return null
  }

  /**
   * Where to click, in page coordinates, or null if the middle of the button isn't visible:
   * scrolled away, covered by something, or outside the window. A real click lands on whatever
   * is at that point, so it must be the button.
   */
  function clickPoint(doc, button) {
    const r = button.getBoundingClientRect()
    if (!r.width || !r.height) return null
    const x = r.left + r.width / 2
    const y = r.top + r.height / 2
    const view = doc.defaultView
    if (view && (x < 0 || y < 0 || x > view.innerWidth || y > view.innerHeight)) return null
    const hit = doc.elementFromPoint(x, y)
    if (!hit || !(hit === button || button.contains(hit))) return null
    return { x, y }
  }

  class Skipper {
    /**
     * click(button) presses the button and returns true, false, or a Promise of either.
     * onSkip(first) is called after a press that worked; first is false for a retry.
     */
    constructor({ doc, click, onSkip = () => {}, now = () => Date.now(), retryMs = 2000, maxAttempts = 3 }) {
      Object.assign(this, { doc, click, onSkip, now, retryMs, maxAttempts })
      this.button = null
      this.attempts = 0
      this.lastClick = -Infinity
      this.busy = false
    }

    /** Looks once; presses Skip if it's shown. Returns true if it tried. */
    tick() {
      if (!adShowing(this.doc)) {
        this.button = null // the ad is over
        this.attempts = 0
        return false
      }
      if (this.busy) return false
      const button = findSkipButton(this.doc)
      if (!button) return false
      if (button !== this.button) {
        this.button = button // a new ad, or YouTube redrew the button
        this.attempts = 0
      }
      const t = this.now()
      if (this.attempts >= this.maxAttempts || t - this.lastClick < this.retryMs) return false
      this.attempts++
      this.lastClick = t
      const first = this.attempts === 1
      this.busy = true
      Promise.resolve()
        .then(() => this.click(button))
        .then(
          ok => ok && this.onSkip(first),
          () => {},
        )
        .finally(() => (this.busy = false))
      return true
    }
  }

  return { findSkipButton, adShowing, clickPoint, Skipper, SKIP_LABEL }
})()

if (typeof module !== 'undefined' && module.exports) {
  module.exports = Autoskip
} else {
  // In the browser.
  let enabled = true
  const store = chrome.storage.local
  store.get({ enabled: true }, v => (enabled = v.enabled))
  chrome.storage.onChanged.addListener(changes => {
    if (changes.enabled) enabled = changes.enabled.newValue
  })
  const skipper = new Autoskip.Skipper({
    doc: document,
    click: async button => {
      const point = Autoskip.clickPoint(document, button)
      if (!point) return false // not visible: retry once it is
      const answer = await chrome.runtime.sendMessage({ type: 'skip', ...point })
      if (!answer || !answer.ok) console.debug('[autoskip-TV] click failed:', answer && answer.error)
      return !!(answer && answer.ok)
    },
    onSkip: first => {
      if (first) store.get({ skipped: 0 }, v => store.set({ skipped: v.skipped + 1 }))
    },
  })
  setInterval(() => {
    if (enabled) skipper.tick()
  }, 500)
}
