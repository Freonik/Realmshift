// The performance test (CI only): starts the servers prepared by run.sh one after another - plain vanilla, vanilla
// Amplified, and Realmshift with the AI plugin - and measures on each the same things where they apply:
//   * tick times (MSPT) and TPS per phase (the PerfHelper plugin logs them: "PERF PHASE ...");
//   * chunk generation: how long a fixed square of chunks takes to generate fully in each ring ("PERF GEN ...");
//   * a player (mineflayer) flying through new terrain (teleported on in steps) and jumping far into new terrain,
//     as the watchdog dump of the user's server (a teleport into the Amplified froze the main thread);
//   * the AI plugin's bots fighting (drills and duels), on Realmshift's server only.
// Writes target/perf/results.json, target/perf/phases.txt (for the profile report) and target/perf/summary.md.
'use strict'

const { spawn } = require('child_process')
const fs = require('fs')
const path = require('path')
const mineflayer = require('mineflayer')

const OUT = process.env.OUT
const PORT = 25599
const CLIENT_VERSION = process.env.CLIENT_VERSION || '1.21.11'
const RADIUS = Number(process.env.GEN_RADIUS || 10) // (2r+1)^2 chunks per area
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))

// where each ring is measured (block x z; nether: the nether, with the Underworld below it on Realmshift)
const ALL_AREAS = [
  ['vanilla', 'overworld', 5000, 0],
  ['amplified', 'overworld', 12500, 0],
  ['mist', 'overworld', 0, -19500],
  ['great_sea', 'overworld', 0, 19500],
  ['far_lands', 'overworld', 32000, 0],
  ['flowery_plains', 'overworld', 39500, 0],
  ['red_plains', 'overworld', 46500, 0],
  ['wavy_lands', 'overworld', 53500, 0],
  ['midnight_forest', 'overworld', 60500, 0],
  ['spikes', 'overworld', 81500, 0],
  ['floating', 'overworld', 88500, 0],
  ['sand', 'overworld', 95500, 0],
  ['chunks', 'overworld', 102500, 0],
  ['decay', 'overworld', 117000, 0],
  ['furtherlands', 'overworld', 124500, 0],
  ['void', 'overworld', 129500, 0],
  ['nether', 'nether', 3000, 0],
  ['underworld_maze', 'nether', 11500, 0]
]
// (QUICK=1: a few areas only, while looking for a cause)
const AREAS = process.env.QUICK === '1'
  ? ALL_AREAS.filter(a => ['vanilla', 'amplified', 'far_lands', 'void', 'nether'].includes(a[0]))
  : ALL_AREAS
// a player flying on (48 blocks a second, about a fast elytra) through new terrain: from x z eastwards
const FLIGHTS = [
  ['vanilla', 3000, 2000],
  ['amplified', 10800, 2000],
  ['far_lands', 28000, 2000],
  ['decay', 113000, 2000]
]
// one long jump into new terrain (as /tp to 7808 -7759 on the user's server)
const JUMPS = [
  ['vanilla', 6000, -6000],
  ['amplified', 7808, -7759],
  ['far_lands', 25000, -25000]
]

const results = { gen: {}, phases: {}, logs: {}, stalls: [] }
const phaseLines = []

function startServer (kind) {
  const dir = path.join(OUT, kind)
  const s = { kind, dir, lines: [], exited: false }
  const log = fs.createWriteStream(path.join(dir, 'console.log'))
  const jvm = ['-Xms2G', '-Xmx3G', '-XX:FlightRecorderOptions:stackdepth=256',
    `-XX:StartFlightRecording:filename=${path.join(dir, 'rec.jfr')},settings=default,dumponexit=true,jdk.ExecutionSample#period=10ms`,
    '-jar', 'paper.jar', '--nogui']
  s.proc = spawn('java', jvm, { cwd: dir })
  let partial = ''
  const onOutput = chunk => {
    log.write(chunk)
    partial += chunk.toString('utf8')
    const parts = partial.split('\n')
    partial = parts.pop()
    for (const l of parts) {
      const line = l.replace(/\x1b\[[0-9;]*m/g, '').replace(/\r$/, '')
      // a stall dump of the probe: its own list, not one of the log's exceptions
      if (/PERF STALL/.test(line)) {
        s.stall = [line.replace(/.*PERF STALL /, '')]
        results.stalls.push({ server: kind, lines: s.stall })
        continue
      }
      if (s.stall && /^\s+at /.test(line)) {
        s.stall.push(line.trim())
        continue
      }
      s.stall = null
      s.lines.push(line)
      const m = line.match(/PERF PHASE (.*)$/)
      if (m) {
        const kv = Object.fromEntries(m[1].split(' ').map(x => x.split('=')))
        results.phases[`${kind}/${kv.name}`] = kv
        phaseLines.push(`${kind}/${kv.name} ${kv.start} ${kv.end}`)
      }
      const g = line.match(/PERF GEN (.*)$/)
      if (g) {
        const kv = Object.fromEntries(g[1].split(' ').map(x => x.split('=')))
        results.gen[`${kind}/${kv.label}`] = kv
      }
    }
  }
  s.proc.stdout.on('data', onOutput)
  s.proc.stderr.on('data', onOutput)
  s.proc.on('exit', code => { s.exited = true; console.log(`${kind}: server exited (${code})`) })
  s.cmd = c => { if (!s.exited) s.proc.stdin.write(c + '\n') }
  s.waitLine = async (re, ms, from = 0) => {
    const end = Date.now() + ms
    for (;;) {
      for (let i = from; i < s.lines.length; i++) if (re.test(s.lines[i])) return i
      if (Date.now() > end || s.exited) return -1
      await sleep(100)
    }
  }
  s.stop = async () => {
    s.cmd('stop')
    const end = Date.now() + 180_000
    while (!s.exited && Date.now() < end) await sleep(500)
    if (!s.exited) s.proc.kill('SIGKILL')
    await new Promise(resolve => log.end(resolve))
  }
  return s
}

async function phase (s, name, ms) {
  s.cmd(`perf phase ${name}`)
  await sleep(ms)
  const from = s.lines.length
  s.cmd('perf end')
  await s.waitLine(/PERF PHASE name=/, 10_000, from)
}

async function gen (s, label, world, x, z, radius = RADIUS) {
  const from = s.lines.length
  s.cmd(`perf gen ${world} ${x} ${z} ${radius} ${label}`)
  const i = await s.waitLine(new RegExp(`PERF GEN label=${label} `), 900_000, from)
  if (i < 0) throw new Error(`${s.kind}: the chunks of ${label} weren't generated`)
  console.log(`${s.kind}: ${s.lines[i].replace(/.*PERF GEN /, '')}`)
  await sleep(2000) // the chunks unload, the server settles
}

async function join (s, name) {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port: PORT, username: name, auth: 'offline', version: CLIENT_VERSION })
  bot.on('error', e => console.log(`${name} client error: ${e.message}`))
  bot.on('kicked', r => console.log(`${name} kicked: ${typeof r === 'string' ? r : JSON.stringify(r)}`))
  const ok = await new Promise(resolve => {
    const t = setTimeout(() => resolve(false), 90_000)
    bot.once('spawn', () => { clearTimeout(t); resolve(true) })
    bot.once('end', r => { clearTimeout(t); resolve(false) })
  })
  if (!ok) throw new Error(`${s.kind}: ${name} couldn't join`)
  s.cmd(`op ${name}`)
  s.cmd(`gamemode creative ${name}`)
  await sleep(1000)
  try { bot.creative.startFlying() } catch (e) { console.log(`${name}: can't fly (${e.message})`) }
  return bot
}

/** A player flying on: teleported 48 blocks further east every second, 30 times, high up (new chunks all the way). */
async function fly (s, bot, label, x, z) {
  s.cmd(`tp ${bot.username} ${x} 320 ${z}`)
  await sleep(8000) // the first chunks around the start
  s.cmd(`perf phase fly:${label}`)
  for (let k = 1; k <= 30; k++) {
    await sleep(1000)
    s.cmd(`tp ${bot.username} ${x + 48 * k} 320 ${z}`)
  }
  await sleep(4000)
  const from = s.lines.length
  s.cmd('perf end')
  await s.waitLine(/PERF PHASE name=/, 10_000, from)
}

/** One long jump into new terrain, then 20 s there. */
async function jump (s, bot, label, x, z) {
  s.cmd('tp ' + bot.username + ' 0 320 0')
  await sleep(6000)
  s.cmd(`perf phase jump:${label}`)
  await sleep(1000)
  s.cmd(`tp ${bot.username} ${x} 320 ${z}`)
  await sleep(20000)
  const from = s.lines.length
  s.cmd('perf end')
  await s.waitLine(/PERF PHASE name=/, 10_000, from)
}

/** The AI plugin's bots fighting: four drills (three bots and one alone, against husks) and two duels at once. */
async function aiFight (s) {
  const y = 250
  s.cmd('forceload add -64 -64 63 63')
  await sleep(15000)
  s.cmd(`fill -60 ${y} -60 60 ${y} 60 minecraft:stone`)
  await sleep(2000)
  const from = s.lines.length
  s.cmd(`perf phase ai:fight`)
  const drills = [['null', -40, -40], ['soul_keepers', 10, -40], ['clown_army', -40, 0], ['royal_army', 10, 0]]
  for (const [f, x, z] of drills) s.cmd(`ai drill ${f} ${x} ${y + 1} ${z}`)
  s.cmd(`ai duel cindercrest 0.9 0.9 -40 ${y + 1} 45`)
  s.cmd(`ai duel law 0.9 0.9 10 ${y + 1} 45`)
  await sleep(3000)
  s.cmd('ai list')
  // the drills end by themselves within 60 s (1200 ticks)
  let drillsDone = 0
  const end = Date.now() + 75_000
  while (Date.now() < end && drillsDone < drills.length) {
    await sleep(1000)
    drillsDone = s.lines.slice(from).filter(l => /\[AI\] Drill /.test(l)).length
  }
  const pf = s.lines.length
  s.cmd('perf end')
  await s.waitLine(/PERF PHASE name=/, 10_000, pf)
  results.ai = {
    bots: (s.lines.slice(from).find(l => /\[AI\] Bots: \d+/.test(l)) || '').replace(/.*\[AI\] /, ''),
    results: s.lines.slice(from).filter(l => /\[AI\] (Drill|Duel) /.test(l)).map(l => l.replace(/.*\[AI\] /, ''))
  }
  s.cmd('ai clear')
  s.cmd('forceload remove all')
  await sleep(3000)
}

function scanLog (s) {
  const pick = re => s.lines.filter(l => re.test(l))
  results.logs[s.kind] = {
    cantKeepUp: pick(/Can't keep up/).length,
    cantKeepUpLines: pick(/Can't keep up/).slice(0, 10),
    // warnings and errors (Via's and the mineflayer client's own noise aside), exceptions
    warnings: pick(/(WARN|ERROR)\]/).filter(l => !/ViaVersion|ViaBackwards|PERF /.test(l)),
    exceptions: pick(/Exception|^\s+at (cz\.|net\.minecraft|org\.bukkit)/).slice(0, 60)
  }
}

async function runServer (kind, scenario) {
  console.log(`----- ${kind}`)
  const s = startServer(kind)
  try {
    if (await s.waitLine(/Done \(/, 900_000) < 0) throw new Error(`${kind}: the server didn't start`)
    await sleep(5000)
    await scenario(s)
  } finally {
    await s.stop()
    scanLog(s)
  }
}

async function main () {
  // plain vanilla: the baseline (the same seed, so the same terrain where Realmshift keeps it vanilla)
  await runServer('vanilla', async s => {
    await gen(s, 'warmup', 'overworld', -3000, -3000, 5)
    await phase(s, 'idle', 20000)
    for (const [label, world, x, z] of AREAS) {
      if (['vanilla', 'amplified', 'far_lands', 'nether'].includes(label)) await gen(s, label, world, x, z)
    }
    const bot = await join(s, 'Flyer')
    await phase(s, 'idle-player', 15000)
    await fly(s, bot, 'vanilla', ...FLIGHTS[0].slice(1))
    await jump(s, bot, 'vanilla', ...JUMPS[0].slice(1))
    bot.quit()
  })
  // vanilla's own Amplified world type: how fast the real thing generates
  await runServer('amplified', async s => {
    await gen(s, 'warmup', 'overworld', -3000, -3000, 5)
    await gen(s, 'amplified', 'overworld', 12500, 0)
    const bot = await join(s, 'Flyer')
    await jump(s, bot, 'amplified', ...JUMPS[1].slice(1))
    bot.quit()
  })
  await runServer('realmshift', async s => {
    await gen(s, 'warmup', 'overworld', -3000, -3000, 5)
    await phase(s, 'idle', 20000)
    for (const [label, world, x, z] of AREAS) await gen(s, label, world, x, z)
    const bot = await join(s, 'Flyer')
    await phase(s, 'idle-player', 15000)
    for (const [label, x, z] of FLIGHTS) await fly(s, bot, label, x, z)
    for (const [label, x, z] of JUMPS) await jump(s, bot, label, x, z)
    s.cmd(`tp ${bot.username} 0 260 0`)
    await aiFight(s)
    s.cmd(`tp ${bot.username} 32000 320 0`)
    await sleep(10000)
    await phase(s, 'idle-player-far-lands', 15000)
    bot.quit()
  })
}

function summary () {
  const g = results.gen
  const ph = results.phases
  const rate = k => g[k] ? Number(g[k].rate) : NaN
  const f1 = v => Number.isFinite(v) ? v.toFixed(1) : '-'
  const base = rate('vanilla/vanilla')
  const out = []
  out.push('## Performance test (Paper 26.3, Realmshift + AI, 2-core runner)')
  out.push('')
  out.push(`Chunk generation: ${(2 * RADIUS + 1) ** 2} chunks per area, generated fully (as a player gets them), one area at a time. ` +
    'Relative = chunks/s against plain vanilla at the same seed (vanilla/vanilla).')
  out.push('')
  out.push('| area | server | chunks/s | s | relative | MSPT avg | MSPT max | ticks > 50 ms |')
  out.push('|---|---|---:|---:|---:|---:|---:|---:|')
  for (const k of Object.keys(g)) {
    if (k.endsWith('/warmup')) continue
    const p = ph[`${k.split('/')[0]}/gen:${k.split('/')[1]}`] || {}
    out.push(`| ${k.split('/')[1]} | ${k.split('/')[0]} | ${f1(rate(k))} | ${g[k].seconds} | ${f1(100 * rate(k) / base)}% | ${p.avg || '-'} | ${p.max || '-'} | ${p.over50 || '-'} |`)
  }
  out.push('')
  out.push('Tick times by phase (fly: a player teleported 48 blocks on every second through new terrain, 30 times; ' +
    'jump: one teleport far into new terrain, then 20 s; ai: 20 AI bots and 8 husks fighting).')
  out.push('')
  out.push('| server | phase | s | TPS | MSPT avg | p50 | p95 | max | ticks > 50 ms | longest gap between ticks (ms) | gaps > 1 s | new chunks |')
  out.push('|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|')
  for (const [k, p] of Object.entries(ph)) {
    if (p.name.startsWith('gen:')) continue
    out.push(`| ${k.split('/')[0]} | ${p.name} | ${p.seconds} | ${p.tps} | ${p.avg} | ${p.p50} | ${p.p95} | ${p.max} | ${p.over50} | ${p.maxgap} | ${p.stalls} | ${p.newchunks} |`)
  }
  if (results.ai) {
    out.push('')
    out.push(`AI fight: ${results.ai.bots}`)
    for (const l of results.ai.results) out.push(`- ${l}`)
  }
  out.push('')
  out.push(`### Stalls (a tick over 1 s: where the main thread was) - ${results.stalls.length} in all, the first of each server`)
  for (const kind of [...new Set(results.stalls.map(x => x.server))]) {
    const st = results.stalls.filter(x => x.server === kind)
    out.push('')
    out.push(`**${kind}**: ${st.length} stalls; the first:`)
    out.push('```')
    for (const x of st[0].lines.slice(0, 45)) out.push(x)
    out.push('```')
  }
  out.push('')
  out.push('### Server logs')
  for (const [kind, l] of Object.entries(results.logs)) {
    out.push('')
    out.push(`**${kind}**: ${l.cantKeepUp} × "Can't keep up", ${l.warnings.length} warnings/errors, ${l.exceptions.length} exception lines`)
    const show = [...l.cantKeepUpLines.slice(0, 3), ...l.warnings.slice(0, 25), ...l.exceptions.slice(0, 25)]
    if (show.length) {
      out.push('```')
      for (const x of show) out.push(x.slice(0, 300))
      out.push('```')
    }
  }
  return out.join('\n')
}

main().then(() => 0, e => { console.log('FAILED: ' + (e && e.stack || e)); return 1 }).then(code => {
  fs.writeFileSync(path.join(OUT, 'results.json'), JSON.stringify(results, null, 1))
  fs.writeFileSync(path.join(OUT, 'phases.txt'), phaseLines.join('\n') + '\n')
  const md = summary()
  fs.writeFileSync(path.join(OUT, 'summary.md'), md + '\n')
  console.log(md)
  process.exit(code)
})
