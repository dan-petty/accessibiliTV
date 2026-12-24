// Rebuilds aes-gcm.js, the encryption inside the phone page. README.md says how to run this.
const assert = require('node:assert/strict')
const { writeFileSync } = require('node:fs')
const { join } = require('node:path')
const { buildSync, transformSync } = require('esbuild')

const target = join(__dirname, '../../main/resources/com/danielpetty/accessibilitv/connect/phone/aes-gcm.js')

// The first step keeps only the code that is used. The second brings its syntax to the level of old phones, and fails when
// that is not possible. In a single step, esbuild would also fail because of code that is never used.
const bundle = buildSync({ entryPoints: [join(__dirname, 'cipher.js')], bundle: true, format: 'esm', write: false })
const { code, warnings } = transformSync(bundle.outputFiles[0].text, {
  banner: '// Built by connect/src/test/js/build-cipher.js from @noble/ciphers. Do not edit.',
  format: 'iife',
  target: ['safari13', 'chrome80'],
})
// About BigInt, which Safari 13 does not have, esbuild only warns.
assert.deepEqual(warnings, [])
writeFileSync(target, code)
