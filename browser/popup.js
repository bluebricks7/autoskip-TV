const store = chrome.storage.local
const box = document.getElementById('enabled')
const count = document.getElementById('count')

store.get({ enabled: true, skipped: 0 }, v => {
  box.checked = v.enabled
  count.textContent = `Ads skipped in this browser: ${v.skipped}`
})
box.addEventListener('change', () => store.set({ enabled: box.checked }))
