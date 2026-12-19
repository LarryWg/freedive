const $ = selector => document.querySelector(selector)
const all = selector => [...document.querySelectorAll(selector)]
const reduced = matchMedia('(prefers-reduced-motion: reduce)')
const compact = matchMedia($('.landscape source').media)
const film = $('#film')
const math = $('#math')
const cabin = $('#cabin')
const sources = $('#how').dataset
const mediaVersion = '?v=0.5.0-film3'
const devices = {pixel: 'Physical Pixel 9', emulator: 'Android emulator'}
const recordedOn = {pixel: 'a physical Pixel 9', emulator: 'an Android emulator'}
const players = [film, math, cabin]
const watching = () => players.some(dialog => dialog.open)
const demo = $('#demo')
const hear = $('#hear')
const replay = $('#replay-scene')
const greet = $('.greet')
const live = element => element.getAttribute('aria-pressed') === 'true'

function choose(button) {
  for (const option of button.parentElement.querySelectorAll('button')) {
    option.setAttribute('aria-pressed', String(option === button))
  }
}

function icon(button, name, label) {
  button.querySelector('use').setAttribute('href', '#' + name)
  button.setAttribute('aria-label', label)
}

function watch(element, threshold, update) {
  const observer = new IntersectionObserver(entries => {
    const entry = entries.at(-1)
    update(entry.isIntersecting && entry.intersectionRatio >= threshold)
  }, {threshold: [0, threshold]})
  observer.observe(element)
}

function portrait(src) {
  const image = new Image()
  image.alt = ''
  image.src = 'assets/' + src + '.webp'
  return image
}

// Keep the still in place until both the clean plate and Pip are ready.
const valley = $('.landscape picture')
let generation = 0
let onStage = true
let greetingTimeout
let animation
let farewell

function stopGreeting() {
  clearTimeout(greetingTimeout)
  greet.classList.remove('hello')
  farewell?.remove()
  farewell = undefined
}

function hello() {
  stopGreeting()
  greet.classList.add('hello')
  if (animation) {
    farewell = portrait('done')
    farewell.className = 'joy'
    greet.append(farewell)
  }
  greetingTimeout = setTimeout(stopGreeting, 1750)
}

async function setStage() {
  const id = ++generation
  stopGreeting()
  $('.landscape > .plate')?.remove()
  animation?.pause?.()
  animation?.remove()
  animation = undefined
  greet.classList.remove('animated')
  valley.hidden = false
  if (reduced.matches || navigator.connection?.saveData) return
  const plate = portrait(compact.matches ? 'hero-portrait-plate' : 'hero-right-plate')
  plate.className = 'plate'
  const video = document.createElement('video')
  const useMovie = video.canPlayType('video/webm; codecs="vp9"') && !/^((?!chrome|android).)*safari/i.test(navigator.userAgent)
  const actor = useMovie ? video : portrait('pip-loop')
  actor.setAttribute('aria-hidden', 'true')
  if (useMovie) {
    video.loop = video.muted = video.playsInline = true
    video.src = 'assets/pip-loop.webm'
  }
  try {
    await Promise.all([plate.decode(), useMovie ? video.play() : actor.decode()])
  } catch {
    video.pause()
    return
  }
  if (id !== generation) {
    video.pause()
    return
  }
  animation = actor
  valley.after(plate)
  greet.classList.add('animated')
  greet.prepend(actor)
  valley.hidden = true
  updateMotion()
}

function updateMotion() {
  if (!(animation instanceof HTMLVideoElement)) return
  if (onStage && !document.hidden && !watching()) animation.play().catch(() => {})
  else animation.pause()
}

greet.addEventListener('click', hello)
compact.addEventListener('change', setStage)
reduced.addEventListener('change', setStage)
watch($('.hero'), .05, shown => {
  onStage = shown
  updateMotion()
})
document.addEventListener('visibilitychange', updateMotion)
setStage()

function chapterButtons(dialog, video, track) {
  const list = dialog.querySelector('.chapters')
  const cues = Array.from(track.cues || [])
  if (!cues.length) return
  for (const cue of cues) {
    const button = document.createElement('button')
    const time = document.createElement('span')
    const seconds = Math.floor(cue.startTime)
    time.textContent = Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0')
    button.append(time, ' ' + cue.text.trim())
    button.addEventListener('click', () => {
      video.currentTime = cue.startTime
      video.play().catch(() => {})
    })
    list.append(button)
  }
  list.hidden = false
  function markChapter() {
    const current = list.children[cues.indexOf(track.activeCues?.[0])]
    list.querySelector('[aria-current]')?.removeAttribute('aria-current')
    if (!current) return
    current.setAttribute('aria-current', 'true')
    if (dialog.open && !list.matches(':focus-within, :hover')) {
      current.scrollIntoView({block: 'nearest', inline: 'nearest', behavior: 'instant'})
    }
  }
  track.addEventListener('cuechange', markChapter)
  markChapter()
}

function loadTake(dialog, video) {
  const base = 'assets/' + dialog.id
  video.src = base + '.mp4' + mediaVersion
  const captions = document.createElement('track')
  Object.assign(captions, {kind: 'captions', label: 'English', srclang: 'en', src: base + '.vtt' + mediaVersion})
  const chapters = document.createElement('track')
  Object.assign(chapters, {kind: 'chapters', label: 'Chapters', srclang: 'en', src: base + '-chapters.vtt' + mediaVersion})
  chapters.addEventListener('load', () => chapterButtons(dialog, video, chapters.track), {once: true})
  video.append(captions, chapters)
  // Load chapter cues even when the viewer turns captions off.
  if (chapters.track) chapters.track.mode = 'hidden'
}

function showVideo(dialog) {
  demo.pause()
  const video = dialog.querySelector('video')
  dialog.querySelector('.video-error')?.remove()
  if (dialog.classList.contains('take') && !video.src) loadTake(dialog, video)
  if (video.error) video.load()
  dialog.showModal()
  updateMotion()
  return video
}

function openVideo(dialog, start = 0) {
  const video = showVideo(dialog)
  video.currentTime = start
  video.play().catch(() => {})
}

$('.film-open').addEventListener('click', () => openVideo(film))
$('.cabin-open').addEventListener('click', () => openVideo(cabin))
for (const dialog of all('dialog.take')) {
  const device = devices[sources[dialog.id]]
  if (!device) continue
  players.push(dialog)
  dialog.querySelector('.device').textContent = device
  $('.takes').hidden = false
  const button = $('.takes [aria-controls="' + dialog.id + '"]')
  button.hidden = false
  button.querySelector('small').textContent = device
  button.addEventListener('click', () => openVideo(dialog))
}
for (const button of all('[data-start]')) {
  button.addEventListener('click', () => openVideo(math, Number(button.dataset.start)))
}
for (const dialog of players) {
  const video = dialog.querySelector('video')
  video.addEventListener('error', () => {
    if (!dialog.open) return
    const message = document.createElement('p')
    message.className = 'video-error'
    message.setAttribute('role', 'alert')
    message.textContent = 'Couldn’t load this video. Close and reopen to retry.'
    dialog.append(message)
  })
  dialog.querySelector('.dismiss').addEventListener('click', () => dialog.close())
  dialog.addEventListener('click', event => {
    if (event.target === dialog) dialog.close()
  })
  dialog.addEventListener('close', () => {
    video.pause()
    if (location.hash === '#' + dialog.id) {
      history.replaceState(null, '', location.pathname + location.search)
    }
    updateMotion()
  })
}

const newClips = all('[data-scene][hidden]')
if (devices[sources.run]) {
  for (const clip of newClips) clip.hidden = false
  $('#run-info').hidden = false
}
const scenes = all('[data-scene]:not([hidden])')
const quote = $('.scene-quote')
const picker = $('.scenes')
const stage = $('.stage')
const clipError = $('.stage .video-error')
describeScene(scenes.find(live))
let autoPlayDemo = !reduced.matches && !navigator.connection?.saveData

function updateDemo() {
  if (demo.error) icon(replay, 'replay', 'Retry recording')
  else if (demo.ended) icon(replay, 'replay', 'Replay recording')
  else if (demo.paused) icon(replay, 'play', 'Play recording')
  else icon(replay, 'pause', 'Pause recording')
  if (demo.muted) icon(hear, 'muted', 'Replay with sound')
  else icon(hear, 'sound', 'Mute recording')
}

function describeScene(button) {
  quote.textContent = button.lastElementChild.textContent
  const caption = [...button.children].map(span => span.textContent.trim()).join('. ')
  demo.setAttribute('aria-label', caption)
  const voice = button.dataset.scene === 'voice'
  const latest = voice || sources.run === 'pixel' || newClips.includes(button)
  let note = 'Recorded on ' + (latest ? recordedOn[sources.run] + ' with GPT-6.2-Sol Ultrafast' : 'a physical Pixel 9')
  if (voice) note += ' and a synthetic voice'
  $('#source-note').textContent = note + '.'
}

function playScene(button, play = true) {
  choose(button)
  describeScene(button)
  clipError.hidden = true
  const name = button.dataset.scene
  demo.src = 'assets/' + name + '.mp4' + mediaVersion
  hear.hidden = name !== 'voice'
  if (hear.hidden) demo.muted = true
  if (play) demo.play().catch(updateDemo)
  else updateDemo()
}

function frameRecording(linked = false) {
  const phone = stage.getBoundingClientRect()
  const controls = picker.getBoundingClientRect()
  const stacked = phone.top >= controls.bottom
  if (!linked && phone.bottom <= innerHeight && phone.top >= 0 && (!stacked || controls.top >= 0)) return
  const fits = stacked && phone.bottom - controls.top + 16 <= innerHeight
  const target = fits ? picker : stage
  target.scrollIntoView({block: fits ? 'start' : 'center', behavior: linked ? 'instant' : 'auto'})
}

function showRecording() {
  const dialog = players.find(player => location.hash === '#' + player.id)
  for (const player of players) {
    if (player.open && player !== dialog) player.close()
  }
  if (dialog) {
    if (dialog.open) return
    // Shared links wait for a tap before playing sound.
    showVideo(dialog).preload = 'metadata'
    return
  }
  const scene = scenes.find(button => location.hash === '#' + button.dataset.scene)
  if (!scene) return
  autoPlayDemo = false
  demo.muted = true
  playScene(scene, !reduced.matches && !navigator.connection?.saveData)
  frameRecording(true)
}

window.addEventListener('hashchange', showRecording)
demo.addEventListener('error', () => {
  clipError.hidden = false
  hear.hidden = true
  updateDemo()
})
showRecording()

for (const event of ['play', 'pause', 'ended', 'volumechange']) demo.addEventListener(event, updateDemo)
for (const button of scenes) {
  button.addEventListener('click', () => {
    autoPlayDemo = false
    playScene(button)
    if (scenes.some(scene => location.hash === '#' + scene.dataset.scene)) {
      history.replaceState(null, '', '#' + button.dataset.scene)
    }
    frameRecording()
  })
}
function toggleScene() {
  autoPlayDemo = false
  if (!demo.src || demo.error) playScene(scenes.find(live))
  else if (demo.paused) demo.play().catch(updateDemo)
  else demo.pause()
}
demo.addEventListener('click', toggleScene)
replay.addEventListener('click', toggleScene)
hear.addEventListener('click', () => {
  autoPlayDemo = false
  demo.muted = !demo.muted
  if (!demo.muted) playScene(scenes[0])
  updateDemo()
})
watch(stage, .22, visible => {
  if (!visible) demo.pause()
  else if (autoPlayDemo && !watching() && !reduced.matches) {
    autoPlayDemo = false
    playScene(scenes[0])
  }
})

const pad = $('.pad')
const pointer = $('#pointer')
const mark = $('.pulse-mark')
const signs = {done: 'M4 12l5 5L20 6', error: 'M12 4v9m0 5v.5', paused: 'M8 6v12m8-12v12'}
const svgNS = 'http://www.w3.org/2000/svg'
const stamp = document.createElementNS(svgNS, 'svg')
const symbol = document.createElementNS(svgNS, 'path')
stamp.setAttribute('viewBox', '0 0 24 24')
stamp.setAttribute('aria-hidden', 'true')
stamp.append(symbol)
mark.append(stamp)

function home() {
  pointer.style.removeProperty('translate')
}

for (const button of all('[data-mood]')) {
  const mood = button.dataset.mood
  const photo = portrait(mood)
  photo.loading = 'lazy'
  button.prepend(photo)
  button.addEventListener('click', () => {
    choose(button)
    home()
    pad.dataset.mode = mood
    $('.mode-preview img').src = photo.src
    $('.mode-preview span').textContent = button.querySelector('span').textContent
    mark.hidden = !signs[mood]
    symbol.setAttribute('d', signs[mood] || '')
  })
}
function trackPointer(event) {
  if (reduced.matches || pad.dataset.mode !== 'idle') return
  const rect = pad.getBoundingClientRect()
  // Align the nib with the finger and keep the face above the label.
  const size = pointer.offsetWidth
  const fit = (n,max) => Math.min(max - size / 2, Math.max(size / 2, n + .412 * size))
  const x = fit(event.clientX - rect.left, rect.width) - rect.width * .5
  const y = fit(event.clientY - rect.top, rect.height * .77) - rect.height * .43
  pointer.style.translate = x + 'px ' + y + 'px'
}
pad.addEventListener('pointerdown', trackPointer)
pad.addEventListener('pointermove', trackPointer)
pad.addEventListener('pointerleave', home)
reduced.addEventListener('change', home)
window.addEventListener('resize', home)

const shot = $('#settings-shot')
for (const button of all('[data-screen]')) {
  button.addEventListener('click', () => {
    if (live(button)) return
    choose(button)
    shot.src = 'assets/' + button.dataset.screen + '.webp'
    shot.alt = button.dataset.screen === 'models' ? 'Freedive’s Android model picker' : 'Agent mode and screen sharing settings'
    if (!reduced.matches) shot.animate([{opacity: .25}, {opacity: 1}], {duration: 320})
    if (shot.getBoundingClientRect().top > innerHeight * .65) shot.scrollIntoView({block: 'center'})
  })
}
