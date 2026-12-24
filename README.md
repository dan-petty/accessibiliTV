# accessibiliTV

An app for Google TV that holds down sudden loud sounds in videos and advertisements, and writes subtitles over whatever
is playing. It is made for people who find loud or sudden sound hard to bear.

**Status: being built.** There is no app to install yet. What exists so far is the tested core: loudness measurement,
the guard that holds sudden sounds down and keeps itself in place, advert hints, subtitle layout, and the rules that stop
a language model from ever weakening protection by itself.

## Test it

You need JDK 21.

```bash
./gradlew :core:test :connect:test
```
