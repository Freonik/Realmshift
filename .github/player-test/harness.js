// Plays Realmshift's server rules with real (scripted) players: starts the Paper server prepared by run.sh (this
// process owns its console, so it types the commands and reads the answers), connects three mineflayer clients -
// Tester, who does everything, Near, who stands within the chat range, and Far, who stands outside it and outside
// the join/quit range - and runs the scenarios. Each scenario prints one "METRICS {...}" JSON line and asserts with wide margins; a failed scenario
// is tried once more from a clean state before it counts as failed. Any exception from the plugin fails the run.
'use strict'

const { spawn } = require('child_process')
const fs = require('fs')
const path = require('path')
const mineflayer = require('mineflayer')
const { Vec3 } = require('vec3')

const ROOT = process.env.ROOT
const PORT = 25599
const CLIENT_VERSION = process.env.CLIENT_VERSION || '1.21.11'
const OVERWORLD = 'minecraft:overworld'
const NETHER = 'minecraft:the_nether'
const HIGH = 200 // the test platforms in the overworld stand this high, above any terrain near 0 0
const UNDER = -300 // and in the Underworld this deep

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))

async function waitFor (test, ms, step = 50) {
  const end = Date.now() + ms
  while (Date.now() < end) {
    if (test()) return true
    await sleep(step)
  }
  return test()
}

// ------------------------------------------------------------------ the server

const log = fs.createWriteStream(path.join(ROOT, 'console.log'))
const lines = []
let serverExited = false
const server = spawn('java', ['-Xms2G', '-Xmx3G', '-jar', 'paper.jar', '--nogui'], { cwd: ROOT })
let partial = ''
function onOutput (chunk) {
  log.write(chunk)
  partial += chunk.toString('utf8')
  const parts = partial.split('\n')
  partial = parts.pop()
  for (const l of parts) lines.push(l.replace(/\x1b\[[0-9;]*m/g, '').replace(/\r$/, ''))
}
server.stdout.on('data', onOutput)
server.stderr.on('data', onOutput)
server.on('exit', code => { serverExited = true; console.log(`server exited (${code})`) })

function cmd (c) {
  if (!serverExited) server.stdin.write(c + '\n')
}

/** Waits for a console line matching re after line index `from`; returns the index of the line or -1. */
async function waitLine (re, ms, from = 0) {
  const end = Date.now() + ms
  for (;;) {
    for (let i = from; i < lines.length; i++) if (re.test(lines[i])) return i
    if (Date.now() > end || serverExited) return -1
    await sleep(100)
  }
}

/** Types a command and returns the console line that answers it (matching `until`), or '' after ms. */
async function query (c, until, ms = 5000) {
  const from = lines.length
  cmd(c)
  const i = await waitLine(until, ms, from)
  return i < 0 ? '' : lines[i]
}

let tags = 0
/** Is the /execute condition true? (`execute <cond> run say <tag>` - the console doesn't echo what it is typed.) */
async function holds (cond, ms = 3000) {
  const tag = `CHECK${++tags}OK`
  const from = lines.length
  cmd(`execute ${cond} run say ${tag}`)
  return await waitLine(new RegExp(`\\b${tag}\\b`), ms, from) >= 0
}

/** Loads (and keeps loaded) the chunks around x z, generating them if needed. */
async function load (dim, x, y, z) {
  cmd(`execute in ${dim} run forceload add ${x - 16} ${z - 16} ${x + 16} ${z + 16}`)
  const end = Date.now() + 120_000
  while (Date.now() < end) {
    if (await holds(`in ${dim} if loaded ${x} ${y} ${z}`, 2000)) return true
  }
  return false
}

/**
 * A stone floor at y-1 with 4 blocks of air above it, 7 x 7 around x z (rebuilt every time: the scenarios dig holes
 * into it). The commands place blocks without block events, so this works in the Underworld too.
 */
async function platform (dim, x, y, z) {
  if (!await load(dim, x, y, z)) throw new Error(`the chunks at ${x} ${z} in ${dim} didn't load`)
  cmd(`execute in ${dim} run fill ${x - 3} ${y} ${z - 3} ${x + 3} ${y + 3} ${z + 3} minecraft:air`)
  cmd(`execute in ${dim} run fill ${x - 3} ${y - 1} ${z - 3} ${x + 3} ${y - 1} ${z + 3} minecraft:stone`)
  if (!await holds(`in ${dim} if block ${x} ${y - 1} ${z} minecraft:stone`)) throw new Error(`no platform at ${x} ${y} ${z} in ${dim}`)
}

// ------------------------------------------------------------------ the rules under test (the plugin's own config)

const rules = {}
function readConfig () {
  const text = fs.readFileSync(path.join(ROOT, 'plugins', 'Realmshift', 'config.yml'), 'utf8')
  const num = (re, fallback) => { const m = text.match(re); return m ? Number(m[1]) : fallback }
  rules.lives = num(/^\s+lives: (\d+)/m, 2)
  rules.banHours = num(/^\s+ban-hours: (\d+)/m, 48)
  rules.chatRadius = num(/^\s+radius: (\d+)/m, 52)
  rules.joinQuitRadius = num(/^\s+proximity-join-quit: (\d+)/m, 224)
  rules.monsters = num(/^\s+monsters: (-?\d+)/m, 5)
  rules.animals = num(/^\s+animals: (-?\d+)/m, 2)
  rules.noRocketsFrom = num(/^no-elytra-rockets-from: (\d+)/m, 110000)
  console.log('rules from config.yml: ' + JSON.stringify(rules))
}

// ------------------------------------------------------------------ the players

/** The names of the top-level commands in a command tree packet (what the client can tab-complete). */
function rootCommands (packet) {
  const root = packet.nodes && packet.nodes[packet.rootIndex]
  if (!root) return null
  return root.children.map(i => packet.nodes[i] && packet.nodes[i].extraNodeData && packet.nodes[i].extraNodeData.name)
    .filter(Boolean)
}

/**
 * Connects a client. What it tracks: every chat line it got, whether its F3 screen is reduced (the login packet's
 * flag, then the entity events 22 = reduced and 23 = full for its own entity: a vanilla client keeps the flag across
 * respawns and world changes, so does this), the command tree, kicks. Resolves to the client, spawned or not.
 */
async function join (name) {
  const c = { name, msgs: [], reduced: null, reducedLog: [], commands: null, kicked: null, deaths: 0, spawned: false }
  const bot = mineflayer.createBot({ host: '127.0.0.1', port: PORT, username: name, auth: 'offline', version: CLIENT_VERSION })
  c.bot = bot
  let id = null
  bot._client.on('login', p => {
    id = p.entityId
    c.reduced = !!p.reducedDebugInfo
    c.reducedLog.push({ at: Date.now(), reduced: c.reduced, by: 'login' })
  })
  bot._client.on('entity_status', p => {
    if (p.entityId === id && (p.entityStatus === 22 || p.entityStatus === 23)) {
      c.reduced = p.entityStatus === 22
      c.reducedLog.push({ at: Date.now(), reduced: c.reduced, by: 'status ' + p.entityStatus })
    }
  })
  bot._client.on('declare_commands', p => {
    try { c.commands = rootCommands(p) } catch (e) { c.commands = null }
  })
  bot.on('messagestr', m => c.msgs.push({ at: Date.now(), text: m }))
  bot.on('kicked', r => { c.kicked = typeof r === 'string' ? r : JSON.stringify(r); console.log(`${name} kicked: ${c.kicked}`) })
  bot.on('error', e => console.log(`${name} client error: ${e.message}`))
  bot.on('death', () => { c.deaths++ })
  c.spawned = await new Promise(resolve => {
    const t = setTimeout(() => resolve(false), 60_000)
    bot.once('spawn', () => { clearTimeout(t); resolve(true) })
    bot.once('end', r => { clearTimeout(t); console.log(`${name}: connection ended (${r})`); resolve(false) })
  })
  if (c.spawned) console.log(`client ${CLIENT_VERSION} joined as ${name}`)
  return c
}

let T, N, F // Tester, Near, Far

/** The chat lines a client got since `since` (ms), as one string per line. */
function said (c, since) {
  return c.msgs.filter(m => m.at >= since).map(m => m.text)
}

/** Teleports a player and waits until its client stands there. */
async function tp (c, dim, x, y, z, yaw = 0) {
  cmd(`execute in ${dim} run tp ${c.name} ${x + 0.5} ${y} ${z + 0.5} ${yaw} 0`)
  const ok = await waitFor(() => c.bot.entity && Math.abs(c.bot.entity.position.x - (x + 0.5)) < 1.5 &&
    Math.abs(c.bot.entity.position.z - (z + 0.5)) < 1.5 && Math.abs(c.bot.entity.position.y - y) < 3, 15_000)
  if (!ok) throw new Error(`${c.name} didn't arrive at ${x} ${y} ${z} in ${dim}`)
  await sleep(500)
}

/** Near stands within the chat range of the Tester's platform, Far outside it and outside the join/quit range. */
const NEAR_X = 20
const FAR_X = () => Math.max(rules.chatRadius, rules.joinQuitRadius) + 76

/** A fresh start: survival, nothing in the inventory, full health and lives, everyone on their platform. */
async function reset () {
  for (const c of [T, N, F]) {
    cmd(`gamemode survival ${c.name}`)
    cmd(`clear ${c.name}`)
    cmd(`effect clear ${c.name}`)
    cmd(`effect give ${c.name} minecraft:instant_health 1 10 true`)
    cmd(`effect give ${c.name} minecraft:saturation 1 10 true`)
  }
  cmd(`realmshift lives ${T.name} ${rules.lives}`)
  await platform(OVERWORLD, 0, HIGH, 0)
  await platform(OVERWORLD, NEAR_X, HIGH, 0)
  await platform(OVERWORLD, FAR_X(), HIGH, 0)
  await tp(T, OVERWORLD, 0, HIGH, 0)
  await tp(N, OVERWORLD, NEAR_X, HIGH, 0)
  await tp(F, OVERWORLD, FAR_X(), HIGH, 0)
  await waitFor(() => T.bot.health >= 19, 3000)
}

// ------------------------------------------------------------------ the scenarios

/** (2) /msg, /tell and /w are blocked for a player (and not in their tab completion). */
async function privateMessages () {
  await reset()
  const since = Date.now()
  const secret = 's' + Math.floor(Math.random() * 1e6)
  for (const c of ['msg', 'tell', 'w']) {
    T.bot.chat(`/${c} ${N.name} ${secret}_${c}`)
    await sleep(700)
  }
  await sleep(2000)
  const replies = said(T, since).filter(t => /Private messages are off/.test(t)).length
  const leaked = said(N, since).filter(t => t.includes(secret))
  const tree = T.commands
  const treeKnown = Array.isArray(tree) && tree.length > 0
  const inTree = treeKnown ? ['msg', 'tell', 'w'].filter(c => tree.includes(c)) : null
  return {
    metrics: { blockedReplies: replies, leakedToNear: leaked, commandTreeSize: treeKnown ? tree.length : null,
      blockedStillInTree: inTree },
    ok: replies >= 3 && leaked.length === 0 && (!treeKnown || inTree.length === 0)
  }
}

/** (3) Chat reaches the players within the range only; with nobody in range the writer is told so. */
async function chatRange () {
  await reset()
  const word = 'hello' + Math.floor(Math.random() * 1e6)
  let since = Date.now()
  T.bot.chat(`${word} everyone`)
  await sleep(2500)
  const first = {
    nearGot: said(N, since).some(t => t.includes(word)),
    farGot: said(F, since).some(t => t.includes(word)),
    writerSaw: said(T, since).some(t => t.includes(word)),
    nobodyHeard: said(T, since).some(t => /Nobody was close enough/.test(t))
  }
  // Near walks off too: nobody in range now
  await platform(OVERWORLD, -FAR_X(), HIGH, 0)
  await tp(N, OVERWORLD, -FAR_X(), HIGH, 0)
  const word2 = word + 'x'
  since = Date.now()
  T.bot.chat(`${word2} anyone`)
  await sleep(2500)
  const second = {
    nearGot: said(N, since).some(t => t.includes(word2)),
    farGot: said(F, since).some(t => t.includes(word2)),
    nobodyHeard: said(T, since).some(t => /Nobody was close enough/.test(t))
  }
  return {
    metrics: { radius: rules.chatRadius, nearAt: NEAR_X, farAt: FAR_X(), withNearInRange: first, withNobodyInRange: second },
    ok: first.nearGot && !first.farGot && !first.nobodyHeard && !second.nearGot && !second.farGot && second.nobodyHeard
  }
}

/** Waits until the Tester's F3 screen is (or isn't) reduced; returns whether it got there and how long it took. */
async function f3 (want, ms = 10_000) {
  const start = Date.now()
  const ok = await waitFor(() => T.reduced === want, ms)
  return { ok, seconds: Math.round((Date.now() - start) / 100) / 10 }
}

/**
 * (4) No F3 coordinates at x 105,000 (the Far Lands) and in the Underworld (nether, y -300); back at x 0, above the
 * nether's floor, after going from the Underworld straight to the overworld, and after a death in the far rings.
 */
async function hiddenCoords () {
  await reset()
  const steps = {}
  steps.atZero = await f3(false, 3000)
  await platform(OVERWORLD, 105000, HIGH, 0)
  await tp(T, OVERWORLD, 105000, HIGH, 0)
  steps.at105000 = await f3(true)
  await tp(T, OVERWORLD, 0, HIGH, 0)
  steps.backAtZero = await f3(false)
  await platform(NETHER, 0, UNDER, 0)
  await tp(T, NETHER, 0, UNDER, 0)
  steps.underworld = await f3(true)
  await platform(NETHER, 0, 100, 0)
  await tp(T, NETHER, 0, 100, 0)
  steps.netherAboveFloor = await f3(false)
  await tp(T, NETHER, 0, UNDER, 0)
  steps.underworldAgain = await f3(true)
  await tp(T, OVERWORLD, 0, HIGH, 0)
  steps.underworldToOverworld = await f3(false)
  await tp(T, OVERWORLD, 105000, HIGH, 0)
  steps.at105000Again = await f3(true)
  if (rules.lives >= 2) { // (with one life the death would ban the Tester)
    const deaths = T.deaths
    cmd(`kill ${T.name}`)
    await waitFor(() => T.deaths > deaths, 5000)
    await waitFor(() => T.bot.health >= 19 && T.bot.entity && Math.abs(T.bot.entity.position.x) < 2000, 10_000)
    await sleep(500)
    steps.respawnAtSpawn = await f3(false)
    cmd(`realmshift lives ${T.name} ${rules.lives}`)
  }
  return {
    metrics: { ...steps, reducedLog: T.reducedLog.slice(-12).map(l => `${l.by}:${l.reduced}`) },
    ok: Object.values(steps).every(s => s.ok)
  }
}

/** How many firework rockets the Tester carries. */
function rockets () {
  return T.bot.inventory.items().filter(i => i.name === 'firework_rocket').reduce((n, i) => n + i.count, 0)
}

/** The fastest the Tester moved (blocks per second, from 100 ms position samples) during ms. */
async function topSpeed (ms) {
  let top = 0
  let last = T.bot.entity.position.clone()
  const end = Date.now() + ms
  while (Date.now() < end) {
    await sleep(100)
    const now = T.bot.entity.position.clone()
    top = Math.max(top, now.distanceTo(last) * 10)
    last = now
  }
  return Math.round(top * 10) / 10
}

/** Glides with an elytra high above x 0 and uses a firework rocket; what happened. */
async function rocketAt (x) {
  await reset()
  cmd(`item replace entity ${T.name} armor.chest with minecraft:elytra`)
  cmd(`give ${T.name} minecraft:firework_rocket 8`)
  cmd(`effect give ${T.name} minecraft:resistance 120 4 true`) // no fall damage: a death would cost a life
  if (!await waitFor(() => rockets() === 8 && T.bot.inventory.slots[6] && T.bot.inventory.slots[6].name === 'elytra', 5000)) {
    throw new Error('no elytra and rockets in the inventory')
  }
  if (!await load(OVERWORLD, x, 300, 0)) throw new Error(`the chunks at ${x} didn't load`)
  await tp(T, OVERWORLD, x, 300, 0, -90) // facing east
  await waitFor(() => !T.bot.entity.onGround && T.bot.entity.velocity.y < -0.1, 3000)
  let flying = false
  for (let i = 0; i < 4 && !flying; i++) {
    await T.bot.elytraFly().catch(e => console.log('elytraFly: ' + e.message))
    flying = await waitFor(() => T.bot.entity.elytraFlying, 1500)
  }
  const rocket = T.bot.inventory.items().find(i => i.name === 'firework_rocket')
  await T.bot.equip(rocket, 'hand')
  const before = rockets()
  const speedBefore = await topSpeed(800)
  let fireworks = 0
  const onSpawn = e => { if (e.name === 'firework_rocket') fireworks++ }
  T.bot.on('entitySpawn', onSpawn)
  let boosted = false
  const onUsed = () => { boosted = true }
  T.bot.on('usedFirework', onUsed)
  T.bot.activateItem()
  const speedAfter = await topSpeed(1500)
  T.bot.deactivateItem()
  T.bot.removeListener('entitySpawn', onSpawn)
  T.bot.removeListener('usedFirework', onUsed)
  await sleep(500)
  const after = rockets()
  await tp(T, OVERWORLD, 0, HIGH, 0)
  cmd(`effect clear ${T.name}`)
  return { x, glided: flying, rocketsBefore: before, rocketsAfter: after, fireworkEntities: fireworks,
    boostSeenByClient: boosted, speedBefore, speedAfter }
}

/** (5) An elytra boost with a firework rocket is cancelled at x 112,500 (past the first Far Lands: the rocket stays) and works at x 0. */
async function elytraRockets () {
  const far = await rocketAt(112500)
  const near = await rocketAt(0)
  return {
    metrics: { noRocketsFrom: rules.noRocketsFrom, far, near },
    ok: far.glided && near.glided && far.rocketsAfter === far.rocketsBefore && far.fireworkEntities === 0 &&
      near.rocketsAfter === near.rocketsBefore - 1 && near.fireworkEntities >= 1
  }
}

/**
 * (10) /realmshift goto takes an admin 300 blocks into a ring: east of 0 0 for the far rings, south for the Great Sea
 * (the Tester is an operator just for this).
 */
async function gotoRings () {
  await reset()
  cmd(`op ${T.name}`)
  await sleep(1500)
  const trips = {}
  try {
    for (const [zone, x, z, name] of [['flowery_plains', 110300, 0, 'Flowery plains'], ['great_sea', 0, 60300, 'Great sea']]) {
      const since = Date.now()
      T.bot.chat(`/realmshift goto ${zone}`)
      const arrived = await waitFor(() => T.bot.entity && Math.abs(T.bot.entity.position.x - (x + 0.5)) < 1.5 &&
        Math.abs(T.bot.entity.position.z - (z + 0.5)) < 1.5, 60_000)
      await sleep(1000)
      trips[zone] = { arrived, told: said(T, since).some(t => t.includes(`You are in ${name}`)),
        at: T.bot.entity && [Math.round(T.bot.entity.position.x), Math.round(T.bot.entity.position.z)] }
    }
  } finally {
    cmd(`deop ${T.name}`)
    await sleep(1000)
    await tp(T, OVERWORLD, 0, HIGH, 0)
  }
  return { metrics: trips, ok: Object.values(trips).every(t => t.arrived && t.told) }
}

/** Digs the block (or gives up after 10 s). */
async function dig (pos) {
  const block = T.bot.blockAt(pos)
  if (!block || block.name === 'air') return 'no block'
  const pick = T.bot.inventory.items().find(i => i.name === 'diamond_pickaxe')
  if (pick) await T.bot.equip(pick, 'hand')
  try {
    await Promise.race([T.bot.dig(block, true), sleep(10_000).then(() => { throw new Error('timeout') })])
    return 'dug'
  } catch (e) {
    try { T.bot.stopDigging() } catch (e2) { }
    return e.message
  }
}

/** Places cobblestone on top of the block (the server's answer is checked by the caller). */
async function place (pos) {
  const cobble = T.bot.inventory.items().find(i => i.name === 'cobblestone')
  if (!cobble) return 'no cobblestone'
  await T.bot.equip(cobble, 'hand')
  try {
    await T.bot.placeBlock(T.bot.blockAt(pos), new Vec3(0, 1, 0))
    return 'placed'
  } catch (e) {
    return e.message
  }
}

/** (6) Breaking and placing blocks is denied in the Underworld (and works on the same platform in the overworld). */
async function underworldLocked () {
  await reset()
  cmd(`give ${T.name} minecraft:diamond_pickaxe`)
  cmd(`give ${T.name} minecraft:cobblestone 8`)
  await waitFor(() => T.bot.inventory.items().some(i => i.name === 'cobblestone'), 5000)
  const result = {}
  for (const [where, dim, y] of [['overworld', OVERWORLD, HIGH], ['underworld', NETHER, UNDER]]) {
    await platform(dim, 0, y, 0)
    await tp(T, dim, 0, y, 0)
    await sleep(1000) // the chunks
    const r = {}
    r.dig = await dig(new Vec3(2, y - 1, 0))
    await sleep(1500)
    r.broken = await holds(`in ${dim} if block 2 ${y - 1} 0 minecraft:air`)
    r.place = await place(new Vec3(-2, y - 1, 0))
    await sleep(1500)
    r.placed = await holds(`in ${dim} if block -2 ${y} 0 minecraft:cobblestone`)
    const seen = T.bot.blockAt(new Vec3(2, y - 1, 0))
    r.clientSeesBlock = seen ? seen.name : null
    result[where] = r
  }
  await tp(T, OVERWORLD, 0, HIGH, 0)
  return {
    metrics: result,
    ok: result.overworld.broken && result.overworld.placed && !result.underworld.broken && !result.underworld.placed
  }
}

/** Kills the Tester and waits for the death and the respawn; returns the chat lines the three got meanwhile. */
async function die () {
  const since = Date.now()
  const deaths = T.deaths
  cmd(`kill ${T.name}`)
  await waitFor(() => T.deaths > deaths, 5000)
  await waitFor(() => T.bot.health >= 19 || T.kicked, 8000)
  await sleep(1500)
  return { died: T.deaths > deaths, tester: said(T, since), near: said(N, since), far: said(F, since) }
}

/**
 * (1) Every death costs a life; the last one bans the player (the message reaches the players nearby only), the
 * banned player can't come back until /realmshift unban, and is back with full lives then.
 */
async function livesAndBan () {
  if (!T.spawned || T.kicked) {
    cmd(`realmshift unban ${T.name}`)
    await sleep(1000)
    T = await join('Tester')
  }
  await reset()
  const m = { lives: rules.lives, banHours: rules.banHours, livesLeft: [] }
  for (let i = 1; i < rules.lives; i++) {
    const d = await die()
    const left = d.tester.map(t => t.match(/You died\. Lives left: (\d+)/)).find(Boolean)
    m.livesLeft.push(left ? Number(left[1]) : null)
    await tp(T, OVERWORLD, 0, HIGH, 0) // back next to Near
  }
  const from = lines.length
  const last = await die()
  const eliminated = new RegExp(`${T.name} ran out of lives and is banned for (\\d+) hours`)
  const banLine = last.tester.map(t => t.match(eliminated)).find(Boolean)
  m.lastDeath = { died: last.died, testerTold: !!banLine, hours: banLine ? Number(banLine[1]) : null,
    nearTold: last.near.some(t => eliminated.test(t)), farTold: last.far.some(t => eliminated.test(t)),
    // (Far stands outside the join/quit range too: it hears nothing of the Tester, not even the kick's quit line)
    nearHeardDeath: last.near.some(t => t.includes(T.name) && !eliminated.test(t)),
    farHeardDeath: last.far.filter(t => t.includes(T.name)) }
  await waitFor(() => T.kicked, 8000)
  m.kicked = T.kicked
  m.consoleLogged = await waitLine(new RegExp(`${T.name} ran out of lives, banned for ${rules.banHours} h`), 2000, from) >= 0
  await sleep(1000)
  const again = await join('Tester')
  m.rejoinWhileBanned = { spawned: again.spawned, reason: again.kicked }
  try { again.bot.quit() } catch (e) { }
  const unban = await query(`realmshift unban ${T.name}`, new RegExp(`${T.name} is unbanned`))
  m.unbanned = !!unban
  await sleep(1000)
  T = await join('Tester')
  m.rejoinAfterUnban = T.spawned
  const livesLine = await query(`realmshift lives ${T.name}`, new RegExp(`${T.name} has \\d+ lives`))
  const lm = livesLine.match(/has (\d+) lives/)
  m.livesAfterUnban = lm ? Number(lm[1]) : null
  const expectedLeft = Array.from({ length: rules.lives - 1 }, (_, i) => rules.lives - 1 - i)
  return {
    metrics: m,
    ok: JSON.stringify(m.livesLeft) === JSON.stringify(expectedLeft) && m.lastDeath.died && m.lastDeath.testerTold &&
      m.lastDeath.hours === rules.banHours && m.lastDeath.nearTold && !m.lastDeath.farTold && m.lastDeath.farHeardDeath.length === 0 &&
      /ran out of lives/i.test(m.kicked || '') && !m.rejoinWhileBanned.spawned && m.consoleLogged &&
      m.unbanned && m.rejoinAfterUnban && m.livesAfterUnban === rules.lives
  }
}

/**
 * (8) "joined / left the game" reach the players within the join/quit range only (Near at 100 blocks, Far beyond
 * the range); the console logs both.
 */
async function joinQuit () {
  if (!T.spawned || T.kicked || !T.bot.entity || T.bot._client.ended) T = await join('Tester') // a failed first try
  await reset()
  const nearAt = 100
  await platform(OVERWORLD, nearAt, HIGH, 0)
  await tp(N, OVERWORLD, nearAt, HIGH, 0)
  let since = Date.now()
  let from = lines.length
  T.bot.quit()
  await sleep(2500)
  const left = new RegExp(`${T.name} left the game`)
  const quit = { nearGot: said(N, since).some(t => left.test(t)), farGot: said(F, since).some(t => left.test(t)),
    consoleLogged: await waitLine(left, 1000, from) >= 0 }
  since = Date.now()
  from = lines.length
  T = await join('Tester') // back where they left, at 0 0
  await sleep(2500)
  const joined = new RegExp(`${T.name} joined the game`)
  const joinM = { spawned: T.spawned, nearGot: said(N, since).some(t => joined.test(t)),
    farGot: said(F, since).some(t => joined.test(t)), consoleLogged: await waitLine(joined, 1000, from) >= 0 }
  return {
    metrics: { radius: rules.joinQuitRadius, nearAt, farAt: FAR_X(), quit, join: joinM },
    ok: quit.nearGot && !quit.farGot && quit.consoleLogged && joinM.spawned && joinM.nearGot && !joinM.farGot &&
      joinM.consoleLogged
  }
}

/** (9) Players can still hurt each other in the Underworld (only its blocks are locked). */
async function underworldPvp () {
  await reset()
  cmd(`give ${T.name} minecraft:iron_sword`)
  await waitFor(() => T.bot.inventory.items().some(i => i.name === 'iron_sword'), 5000)
  await platform(NETHER, 0, UNDER, 0)
  await tp(T, NETHER, 0, UNDER, 0)
  await tp(N, NETHER, 2, UNDER, 0)
  await sleep(1000)
  const sword = T.bot.inventory.items().find(i => i.name === 'iron_sword')
  await T.bot.equip(sword, 'hand')
  const healthBefore = N.bot.health
  let hits = 0
  let hurt = false
  const onHurt = e => { if (e && N.bot.entity && e.id === N.bot.entity.id) hurt = true }
  N.bot.on('entityHurt', onHurt)
  for (let i = 0; i < 5 && !hurt; i++) {
    const target = T.bot.players[N.name] && T.bot.players[N.name].entity
    if (target) {
      await T.bot.lookAt(target.position.offset(0, 1.5, 0), true)
      T.bot.attack(target)
      hits++
    }
    await waitFor(() => hurt || N.bot.health < healthBefore, 800)
  }
  N.bot.removeListener('entityHurt', onHurt)
  await sleep(300)
  const healthAfter = N.bot.health
  const inUnderworld = N.bot.entity.position.y < 0 && T.bot.entity.position.y < 0
  await tp(T, OVERWORLD, 0, HIGH, 0)
  await tp(N, OVERWORLD, NEAR_X, HIGH, 0)
  return {
    metrics: { y: UNDER, swings: hits, hurtSeen: hurt, healthBefore, healthAfter, inUnderworld },
    ok: inUnderworld && healthAfter < healthBefore
  }
}

/** (7) The mob caps are in force in every world, and nothing breaks with players online at night. */
async function mobCaps () {
  await reset()
  const capsLine = lines.find(l => /Mob caps in force: /.test(l)) || ''
  const caps = [...capsLine.replace(/.*Mob caps in force: /, '').matchAll(/(\S+) (-?\d+)\/(-?\d+)/g)]
    .map(m => ({ world: m[1], monsters: +m[2], animals: +m[3] }))
  const capsOk = caps.length >= 3 && caps.every(c => (rules.monsters < 0 || c.monsters === rules.monsters) &&
    (rules.animals < 0 || c.animals === rules.animals))
  // a minute of night around the players, then what the area limit saw near the Tester
  cmd('time set midnight')
  await sleep(60_000)
  cmd('time set noon')
  const re = /Mob caps in \S+: monsters (-?\d+), animals (-?\d+)\. Within 64 blocks \(any height\): monsters (\d+), animals (\d+)\. Natural spawns since the start: (\d+) let through, (\d+) stopped/
  let mobs = await query(`execute as ${T.name} at ${T.name} run realmshift mobs`, re)
  if (!mobs) mobs = await query('realmshift mobs', re)
  const mm = mobs.match(re)
  const here = mm ? { monsters: +mm[1], animals: +mm[2], nearMonsters: +mm[3], nearAnimals: +mm[4], spawned: +mm[5], stopped: +mm[6] } : null
  const online = [T, N, F].map(c => !!(c.bot.entity && !c.kicked))
  return {
    metrics: { capsLine: capsLine.replace(/.*Mob caps/, 'Mob caps'), caps, here, online },
    ok: capsOk && !!here && here.monsters === rules.monsters && here.animals === rules.animals && online.every(Boolean)
  }
}

// ------------------------------------------------------------------ main

async function main () {
  if (await waitLine(/Done \(/, 900_000) < 0) throw new Error("the server didn't start")
  for (const p of ['ViaVersion', 'ViaBackwards', 'Realmshift']) {
    console.log(`${p} enabled: ${lines.some(l => new RegExp(`Enabling ${p} v`).test(l))}`)
  }
  readConfig()
  for (const g of ['advance_time false', 'doDaylightCycle false', 'advance_weather false', 'doWeatherCycle false']) cmd(`gamerule ${g}`)
  cmd('time set noon')
  cmd('weather clear')
  cmd('difficulty normal')
  await sleep(3000)
  N = await join('Near')
  F = await join('Far')
  T = await join('Tester')
  if (!T.spawned || !N.spawned || !F.spawned) throw new Error('the clients could not join')
  await sleep(2000)

  const scenarios = [
    ['2', '/msg, /tell, /w blocked', privateMessages],
    ['3', 'chat reaches only the players in range', chatRange],
    ['4', 'no F3 coordinates at x 105000 and in the Underworld, back at x 0', hiddenCoords],
    ['5', 'no elytra rocket boost at x 112500, works at x 0', elytraRockets],
    ['10', '/realmshift goto takes an admin into the rings', gotoRings],
    ['6', 'no breaking or placing in the Underworld', underworldLocked],
    ['9', 'PvP works in the Underworld', underworldPvp],
    ['8', 'join and quit lines only within range, logged', joinQuit],
    ['1', 'lives run out: banned, back after unban', livesAndBan],
    ['7', 'mob caps in force, nothing breaks with players online', mobCaps]
  ]
  let failed = 0
  for (const [id, title, run] of scenarios) {
    let result
    for (let attempt = 1; attempt <= 2; attempt++) {
      try {
        result = await run()
      } catch (e) {
        result = { metrics: { error: e.message }, ok: false }
      }
      console.log('METRICS ' + JSON.stringify({ scenario: id, title, attempt, pass: result.ok, ...result.metrics }))
      if (result.ok) break
    }
    if (result.ok) {
      console.log(`::notice::(${id}) ${title}: passed ${JSON.stringify(result.metrics)}`)
    } else {
      failed++
      console.log(`::error::(${id}) ${title}: FAILED ${JSON.stringify(result.metrics)}`)
    }
  }
  return failed
}

let code = 1
main().then(failed => { code = failed ? 1 : 0 }, e => { console.log('::error::' + e.message) })
  .finally(async () => {
    for (const c of [T, N, F]) { try { c && c.bot.quit() } catch (e) { } }
    cmd('stop')
    await waitFor(() => serverExited, 90_000, 500)
    if (!serverExited) server.kill('SIGKILL')
    // an exception anywhere in the plugin: a stack frame of it, or an event the server couldn't pass to it
    const errors = lines.filter(l => /\bat cz\.realmshift\./.test(l) || /Could not pass event .* to Realmshift/.test(l) ||
      (/\[Realmshift\]/.test(l) && /Exception|\bERROR\b|Error:/.test(l)))
    if (errors.length) { console.log('::error::exceptions from the plugin in the log'); errors.slice(0, 40).forEach(l => console.log(l)); code = 1 }
    lines.filter(l => /\[Realmshift\]|ViaVersion|ViaBackwards/.test(l)).slice(0, 80).forEach(l => console.log(l))
    if (code) console.log(lines.slice(-150).join('\n'))
    log.end()
    process.exit(code)
  })
