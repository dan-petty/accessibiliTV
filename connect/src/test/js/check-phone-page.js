// Opens the phone page in Chromium at the size of a phone, uses it like a person would, and compares what arrives on
// the TV's side. Leaves a picture of every state. Arguments go to Gradle. README.md says how to run this.
const assert = require('node:assert/strict')
const { execFileSync, spawn } = require('node:child_process')
const { mkdirSync } = require('node:fs')
const { networkInterfaces } = require('node:os')
const { join } = require('node:path')
const { createInterface } = require('node:readline')
const { chromium } = require('playwright')

const root = join(__dirname, '../../../..')
const pictures = join(root, 'connect/build/phone-page')
const typed = {
  'Address of the home server': 'http://192.168.1.20:8080',
  'Token of the home server': 'Grüße, "日本語" \\ 🔑',
  'API key': 'sk-ant-api03-0OolI1' + 'x'.repeat(80),
  'What should be different?': 'Advertisements are too loud',
}
const received = {
  server: typed['Address of the home server'],
  token: typed['Token of the home server'],
  key: typed['API key'],
  wish: typed['What should be different?'],
}

// Browsers trust pages from this computer more than pages from the network, so the page comes from a network address.
const address = Object.values(networkInterfaces()).flat().find(it => it.family === 'IPv4' && !it.internal)
const init = join(__dirname, 'test-classpath.init.gradle.kts')
const gradle = ['--init-script', init, '-q', ...process.argv.slice(2), ':connect:printTestClasspath']
// The first start of Gradle prints more than the classpath.
const classpath = execFileSync(join(root, 'gradlew'), gradle, { cwd: root, encoding: 'utf8' }).trim().split('\n').pop()
const program = 'com.danielpetty.accessibilitv.connect.phone.ServePhonePageKt'
const java = ['-Dstdout.encoding=UTF-8', '-cp', classpath, program, address.address]
const tv = spawn('java', java, { stdio: ['ignore', 'pipe', 'inherit'] })
process.on('exit', () => tv.kill())
const lines = createInterface({ input: tv.stdout })[Symbol.asyncIterator]()
const nextLine = async () => (await lines.next()).value

async function check(browser, colorScheme) {
  const url = await nextLine()
  const context = await browser.newContext({
    viewport: { width: 360, height: 740 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true, colorScheme,
  })
  // Safari 13 has no BigInt. The encryption has to do without it.
  await context.addInitScript(() => { delete window.BigInt })
  const open = async address => {
    const page = await context.newPage()
    page.on('request', request => assert.equal(new URL(request.url()).host, new URL(url).host))
    page.on('pageerror', error => assert.fail(error))
    page.on('console', line => {
      // The browser reports answers other than 200 by itself. Anything else would be a fault in the page.
      if (!line.text().startsWith('Failed to load resource')) assert.fail(line.text())
    })
    await page.goto(address)
    return page
  }
  const picture = (page, name) => page.screenshot({ path: join(pictures, `${name}-${colorScheme}.png`), fullPage: true })
  const fillIn = async page => {
    for (const [label, text] of Object.entries(typed)) await page.getByLabel(label).fill(` ${text} `)
  }
  const send = page => page.getByRole('button', { name: 'Send to the TV' }).tap()
  const message = async (page, text) => {
    await page.getByRole('status').getByText(text).waitFor()
    assert.equal(await page.evaluate(() => document.activeElement.id), 'message')
  }

  const page = await open(url)
  assert.equal(await page.evaluate(() => isSecureContext), false)
  assert.equal(await page.title(), 'accessibiliTV')
  assert.equal(await page.getByLabel('Address').inputValue(), '192.168.1.20', 'what is known already is there')
  const helped = await page.locator('input').evaluateAll(inputs => inputs.map(input => input.spellcheck && input.autocapitalize === 'sentences'))
  assert.deepEqual(helped, [false, false, false, true], 'the phone corrects sentences and nothing else')
  await picture(page, '1-empty')

  await page.getByLabel('Address').fill('  ')
  await send(page)
  assert.equal(await page.evaluate(() => document.activeElement.id), 'field0', 'the first missing field gets the focus')

  await fillIn(page)
  await picture(page, '2-typed')
  const kinds = () => page.locator('input').evaluateAll(inputs => inputs.map(input => input.type))
  assert.deepEqual(await kinds(), ['text', 'password', 'password', 'text'])
  const hints = await page.locator('input').evaluateAll(inputs => inputs.map(input => input.autocomplete))
  assert.deepEqual(hints, ['off', 'one-time-code', 'one-time-code', 'off'], 'the browser does not offer to save a secret')
  await page.getByRole('button', { name: 'Show what I typed' }).tap()
  assert.deepEqual(await kinds(), ['text', 'text', 'text', 'text'])
  await picture(page, '3-shown')
  await page.getByRole('button', { name: 'Hide what I typed' }).tap()
  assert.deepEqual(await kinds(), ['text', 'password', 'password', 'text'])

  const stranger = await open(url.replace(/#.*/, '#' + 'A'.repeat(43)))
  await fillIn(stranger)
  await send(stranger)
  await message(stranger, 'This page does not belong to the code on the TV.')
  await picture(stranger, '4-refused')

  const incomplete = await open(url.replace(/#.*/, ''))
  await message(incomplete, 'The address of this page is not complete.')
  await picture(incomplete, '5-incomplete')
  await Promise.all([incomplete.waitForEvent('load'), incomplete.evaluate(hash => { location.hash = hash }, new URL(url).hash)])
  await incomplete.getByLabel('API key').waitFor()

  await send(page)
  await message(page, 'Sent. You can close this page.')
  assert.deepEqual(JSON.parse(await nextLine()), received)
  assert.equal(await page.locator('input').count(), 0)
  await picture(page, '6-sent')

  await send(stranger)
  await message(stranger, 'The TV is no longer waiting. Start again on the TV.')
  assert.equal(await stranger.getByLabel('API key').inputValue(), typed['API key'], 'what was typed is not lost')
  await picture(stranger, '7-gone')
  await context.close()
}

async function main() {
  mkdirSync(pictures, { recursive: true })
  const browser = await chromium.launch()
  for (const colorScheme of ['light', 'dark']) await check(browser, colorScheme)
  await browser.close()
  console.log(`The phone page works. Pictures are in ${pictures}`)
  process.exit()
}

main()
