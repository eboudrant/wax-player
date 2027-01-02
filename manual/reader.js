// The booklet on a screen: two pages side by side in a large window, one on a phone or when the browser zooms in. The address has the page, as #p12.
const pages = [...document.querySelectorAll('.page')], wide = matchMedia('(min-width: 760px) and (min-height: 560px)')
const body = document.body, bar = document.createElement('nav')
body.classList.add('reader')
bar.className = 'bar'
bar.innerHTML = '<a href="#p2">Contents</a><button aria-label="Previous page">&lt;</button><output aria-live="polite"></output>'
  + '<button aria-label="Next page">&gt;</button><button>Print</button>'
body.append(bar)
const [back, on, print] = bar.querySelectorAll('button'), says = bar.querySelector('output')
let at = 0

// The cover and the back are alone; between them the left page has an even number.
const two = () => wide.matches && innerWidth / innerHeight > 1
function shown(i) {
  if (!two() || i === 0 || i === pages.length - 1) return [i]
  const left = i % 2 ? i : i - 1
  return [left, left + 1]
}
const real = i => wide.matches || !pages[i].classList.contains('notes') // a phone has no use for empty lines

// The keyboard and a screen reader go on from the page that is opened.
function read(page) {
  const title = page.querySelector('h2') ?? page
  title.tabIndex = -1
  title.focus({ preventScroll: true })
}

function show(i) {
  at = Math.max(0, Math.min(pages.length - 1, i))
  const open = shown(at), focused = document.activeElement, was = focused?.closest('.page')
  pages.forEach((page, n) => {
    page.classList.toggle('open', open.includes(n))
    page.classList.toggle('left', open.length > 1 && n === open[0])
    page.classList.toggle('right', open.length > 1 && n === open[1])
  })
  const mm = 96 / 25.4
  body.style.setProperty('--size', Math.min((innerHeight - 52 - 32) / (210 * mm), (innerWidth - 32) / (148 * mm * open.length)))
  says.textContent = open.map(n => n + 1).join('-') + ' / ' + pages.length
  back.disabled = open[0] === 0
  on.disabled = open.at(-1) === pages.length - 1
  // What had the focus may be hidden or disabled now.
  if (was && !open.includes(pages.indexOf(was))) read(pages[at])
  else if (focused === back && back.disabled) on.focus()
  else if (focused === on && on.disabled) back.focus()
}

function go(i) {
  try { history.replaceState(null, '', '#p' + (i + 1)) } catch { /* in a closed frame there is no address to change */ }
  show(i)
  scrollTo(0, 0)
}
function turn(by) {
  const open = shown(at)
  let to = by > 0 ? open.at(-1) + 1 : open[0] - 1
  while (pages[to] && !real(to)) to += by
  if (pages[to]) go(to)
}
// A page's title as an address, #finding-music: another version may have it on another page.
const named = page => (page.querySelector('h2')?.textContent ?? '').toLowerCase().replace(/[^a-z0-9]+/g, '-')
const asked = () => {
  const hash = location.hash.slice(1)
  const found = pages.findIndex(page => hash && (page.id === hash || named(page) === hash))
  show(found < 0 ? 0 : found)
  scrollTo(0, 0)
}

addEventListener('click', event => {
  const found = event.target.closest?.('a[href^="#p"]')
  if (!found) return
  event.preventDefault()
  go(Number(found.hash.slice(2)) - 1)
  read(pages[at])
})
back.onclick = () => turn(-1)
on.onclick = () => turn(1)
print.onclick = () => window.print()
addEventListener('hashchange', asked)
addEventListener('resize', () => show(at))
addEventListener('keydown', event => {
  if (event.metaKey || event.ctrlKey || event.altKey || event.target.closest?.('.versions')) return
  if (event.key === 'ArrowRight') turn(1)
  else if (event.key === 'ArrowLeft') turn(-1)
  else if (!wide.matches) return // a page on a phone is longer than the screen: these keys scroll it
  else if (event.key === 'PageDown') turn(1)
  else if (event.key === 'PageUp') turn(-1)
  else if (event.key === 'Home') go(0)
  else if (event.key === 'End') go(pages.length - 1)
  else return
  event.preventDefault()
})

// The gestures that somebody found stay ticked, in this browser only. Nothing else is kept, and nothing before the first tick.
for (const box of document.querySelectorAll('.cells input')) {
  try { box.checked = localStorage.getItem(box.id) === 'yes' } catch { /* a closed frame keeps nothing */ }
  box.onchange = () => {
    try { box.checked ? localStorage.setItem(box.id, 'yes') : localStorage.removeItem(box.id) } catch { /* as above */ }
  }
}

// On the website each version of the guide has its own address, and one list names them all: so an old one knows the new ones too.
// Only what looks as it should is taken from the list, and only as text. Without it there is no menu, and all else works.
const PLACE = /^\/manual\/(server\/[a-z]{2})\/(\d{1,3}\.\d{1,3}\.\d{1,3})\/$/, STATES = { released: '', test: ' (test)' }
async function versions() {
  const here = PLACE.exec(location.pathname)
  if (!here) return
  const answer = await fetch('/manual/server/versions.json', { credentials: 'omit', redirect: 'error', cache: 'no-cache' })
  if (!answer.ok) return
  const list = (await answer.json()).slice(0, 100).flatMap(one => {
    const place = PLACE.exec(one?.path)
    return place && place[1] === here[1] && Object.hasOwn(STATES, one.state) ? [{ path: place[0], name: place[2] + STATES[one.state] }] : []
  })
  if (!list.length) return
  const menu = document.createElement('details'), name = document.createElement('summary'), all = document.createElement('ul')
  menu.className = 'versions'
  name.textContent = list.find(one => one.path === here[0])?.name ?? here[2]
  name.setAttribute('aria-label', name.textContent + ', version of this guide')
  const links = list.map(one => {
    const line = document.createElement('li'), link = document.createElement('a')
    link.href = one.path
    link.textContent = one.name
    if (one.path === here[0]) link.setAttribute('aria-current', 'page')
    line.append(link)
    all.append(line)
    return link
  })
  menu.append(name, all)
  // At the end of the bar in a large window; on a phone on the cover, in the place of its edition, and each page says the version at its foot.
  const edition = document.querySelector('.foot > span')
  const place = () => {
    edition.hidden = !wide.matches
    wide.matches ? bar.append(menu) : edition.after(menu)
  }
  wide.addEventListener('change', place)
  place()
  for (const foot of document.querySelectorAll('footer')) {
    const version = document.createElement('span')
    version.textContent = ' \u00b7 ' + name.textContent
    foot.append(version)
  }
  // The same chapter in the other version; its cover, if it has none of that name.
  menu.ontoggle = () => { for (const link of links) link.hash = named(pages[at]) }
  addEventListener('click', event => { if (!menu.contains(event.target)) menu.open = false })
  menu.addEventListener('focusout', event => { if (event.relatedTarget && !menu.contains(event.relatedTarget)) menu.open = false })
  menu.onkeydown = event => {
    if (event.key !== 'Escape' || !menu.open) return
    menu.open = false
    name.focus()
  }
}
versions().catch(() => { /* no list, or not as it should be */ })

// A finger to the side turns the page too, when it did not go up or down.
let from = null
addEventListener('touchstart', event => { from = event.touches.length === 1 ? event.touches[0] : null }, { passive: true })
addEventListener('touchend', event => {
  if (!from || (visualViewport?.scale ?? 1) > 1.05) return
  const to = event.changedTouches[0], x = to.clientX - from.clientX, y = to.clientY - from.clientY
  if (Math.abs(x) > 60 && Math.abs(x) > 2 * Math.abs(y)) turn(x < 0 ? 1 : -1)
  from = null
}, { passive: true })
asked()
