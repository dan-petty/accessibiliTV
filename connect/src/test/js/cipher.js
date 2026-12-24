import { gcm } from '@noble/ciphers/aes.js'

window.encryptAesGcm = (key, nonce, context, text) => gcm(key, nonce, context).encrypt(text)
