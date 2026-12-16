// Run with: cd browser && npm install && npm test
const assert = require('node:assert/strict')
const { beforeEach, describe, it } = require('node:test')
const { JSDOM } = require('jsdom')
const { clickPoint, findSkipButton, Skipper } = require('../skip.js')

let doc
let clicks

// jsdom does no layout, so treat anything not hidden with display: none as on screen.
function page(html) {
  const dom = new JSDOM(`<div id="movie_player" class="html5-video-player">${html}</div>`)
  dom.window.Element.prototype.getClientRects = function () {
    for (let el = this; el; el = el.parentElement) {
      if (el.style && el.style.display === 'none') return []
    }
    return [{}]
  }
  doc = dom.window.document
  clicks = 0
  doc.addEventListener('click', () => clicks++)
  return doc
}

const player = () => doc.getElementById('movie_player')
const adOn = () => player().classList.add('ad-showing')
const adOff = () => player().classList.remove('ad-showing')

describe('finding the Skip button', () => {
  it('finds the current button during an ad only', () => {
    page('<div class="video-ads"><button class="ytp-skip-ad-button">Skip</button></div>')
    assert.equal(findSkipButton(doc), null)
    adOn()
    assert.equal(findSkipButton(doc).textContent, 'Skip')
  })

  it('ignores a button that is still hidden or disabled', () => {
    page('<div class="video-ads"><button class="ytp-skip-ad-button" style="display:none">Skip</button></div>')
    adOn()
    assert.equal(findSkipButton(doc), null)
    page('<div class="video-ads"><button class="ytp-ad-skip-button" disabled>Skip ad</button></div>')
    adOn()
    assert.equal(findSkipButton(doc), null)
  })

  it('recognises the Skip label in other languages, and only that', () => {
    const { isSkipLabel } = require('../skip.js')
    for (const text of ['Skip ads ▸|', 'Omitir anuncios', 'Pular anúncio', 'Werbung überspringen', 'Ignorer l’annonce', 'スキップ', 'स्किप करें']) {
      assert.ok(isSkipLabel(text), text)
    }
    for (const text of ['Skip intro', 'Skip this video in 5', 'Visit advertiser', '']) {
      assert.ok(!isSkipLabel(text), text)
    }
  })

  it('finds a renamed button by its class name in any language', () => {
    page('<div class="video-ads"><button class="ytp-skip-ad-button-v9">Werbung überspringen</button><button class="ytp-ad-preview-skip">5</button></div>')
    adOn()
    assert.equal(findSkipButton(doc).textContent, 'Werbung überspringen')
  })

  it('falls back to the label if YouTube renames the classes', () => {
    page('<div class="video-ads"><div role="button" class="new-name"> Skip  ads </div></div>')
    adOn()
    assert.ok(findSkipButton(doc))
  })

  it('never clicks other buttons, or Skip buttons outside the ad', () => {
    page(
      '<div class="video-ads"><button>Visit advertiser</button><button>Skip this video</button></div>' +
        '<button class="ytp-next-button">Skip</button>',
    )
    adOn()
    assert.equal(findSkipButton(doc), null)
  })
})

describe('clicking', () => {
  let now
  let skipper
  let reported

  beforeEach(() => {
    page('<div class="video-ads"><button class="ytp-skip-ad-button">Skip</button></div>')
    now = 0
    reported = []
    skipper = new Skipper({
      doc,
      now: () => now,
      click: b => (b.click(), true),
      onSkip: first => reported.push(first),
    })
  })

  const settle = () => new Promise(r => setImmediate(r)) // let the click finish

  it('clicks once Skip shows, retries 2 seconds apart, 3 times at most', async () => {
    assert.equal(skipper.tick(), false) // no ad
    adOn()
    assert.equal(skipper.tick(), true)
    await settle()
    now += 500
    assert.equal(skipper.tick(), false) // too soon
    now += 1500
    assert.equal(skipper.tick(), true)
    await settle()
    now += 2000
    assert.equal(skipper.tick(), true)
    await settle()
    now += 2000
    assert.equal(skipper.tick(), false) // used up
    assert.equal(clicks, 3)
    assert.deepEqual(reported, [true, false, false])
  })

  it('starts again for the next ad', async () => {
    adOn()
    for (let i = 0; i < 4; i++, now += 2000) {
      skipper.tick()
      await settle()
    }
    adOff()
    skipper.tick()
    adOn()
    now += 2000
    assert.equal(skipper.tick(), true)
    await settle()
    assert.deepEqual(reported, [true, false, false, true])
  })

  it('counts a press only if it worked', async () => {
    skipper.click = () => Promise.resolve(false) // e.g. the button was covered
    adOn()
    assert.equal(skipper.tick(), true)
    await settle()
    assert.deepEqual(reported, [])
  })
})

describe('where to click', () => {
  function at(rect, hit) {
    page('<div class="video-ads"><button class="ytp-skip-ad-button">Skip <span>▶</span></button></div>')
    const button = doc.querySelector('button')
    button.getBoundingClientRect = () => ({ left: rect[0], top: rect[1], width: rect[2], height: rect[3] })
    doc.elementFromPoint = () => (hit === 'button' ? button : hit === 'icon' ? button.querySelector('span') : doc.body)
    return clickPoint(doc, button)
  }

  it('clicks the middle of the button', () => {
    assert.deepEqual(at([100, 200, 80, 40], 'button'), { x: 140, y: 220 })
    assert.deepEqual(at([100, 200, 80, 40], 'icon'), { x: 140, y: 220 })
  })

  it('never clicks when something else is on top, or the button is off screen', () => {
    assert.equal(at([100, 200, 80, 40], 'other'), null)
    assert.equal(at([100, -100, 80, 40], 'button'), null)
    assert.equal(at([0, 0, 0, 0], 'button'), null)
  })
})
