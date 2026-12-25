# A computer in your home that helps accessibiliTV

This folder turns a computer in your home into a helper for the TV. It can do two things:

- write live subtitles for what the TV plays, and
- say what a loud sound was, for example a siren or applause.

You do not need it. **The protection from loud and sudden sound runs on the TV alone and never waits for this computer.**
When the computer is off, slow or gone, only what it adds is missing.

## What you need

- A computer with Linux that is switched on while you watch. This folder is not made for Windows or a Mac.
- An Intel or AMD processor with AVX2, or a 64-bit ARM processor. Many older Celeron, Pentium and NAS processors have no
  AVX2: `grep -c avx2 /proc/cpuinfo` then shows 0.
- [Docker Engine](https://docs.docker.com/engine/install/) with its Compose plugin.
- About 3 GB of free disk space, or 8 GB with the small [language model](#add-a-language-model).
- About 1.2 GB of free memory, or 5 GB with the small language model.

A graphics card is not needed, but it makes the subtitles faster. It has to be an NVIDIA RTX 20 or newer in a computer with an
Intel or AMD processor, and it needs the
[NVIDIA Container Toolkit](https://docs.nvidia.com/datacenter/cloud-native/container-toolkit/latest/install-guide.html).
The programs for it are much larger. 20 GB of free disk space should be enough then, but that is a guess.

### Is the computer fast enough?

The subtitles are made in pieces of 160 ms. The computer keeps up when it needs clearly less time than that for each piece.

| Computer | Time for one piece | Measured by |
|---|---|---|
| NVIDIA RTX 4090 | 2.3 ms | [NVIDIA][nvidia] |
| Intel Core i7-11700K, 8 threads | 27 ms | [NVIDIA][nvidia], probably with a program built for exactly this processor |
| Intel Xeon Platinum 8370C, 4 threads | 58 to 61 ms | [a user][user], with an older version of the program used here |
| Intel Xeon 6975P-C, 4 virtual processors | 74 ms | this project, on a [machine of GitHub](../.github/workflows/home-server.yml), with exactly what is in this folder |
| AMD EPYC 7763, 4 virtual processors | 83 ms | this project, in the same way |
| AMD EPYC 9V45, 4 virtual processors | 85 ms | this project, in the same way |
| AMD EPYC 9V74, 4 virtual processors | 91 to 99 ms | this project, in the same way |

So four quick processor cores are enough for one TV. Nobody has published figures for an Intel N100, a Raspberry Pi or a NAS.
Once everything is installed, you can measure your own computer (see [Check](#check)).

The computers in the last four lines were also asked in the same way as the TV does it. The last word before a pause was there
in pale letters after at most 1 second, and for good after 1.0 to 1.6 seconds. The model for other languages is about as fast.
A real TV in a real home may take a little longer.

In [another test][delay] with a similar model, about 5 of 100 words were wrong in clear speech. With music under the voice it
was about 9 of 100, but only longer pieces of 560 ms were tried there, so expect no better with the short ones.

A name for a loud sound took 0.2 seconds, and the first one after a start took 2 seconds, because the model is loaded then. For
800 everyday sounds, mixed with speech as it happens on TV, about two of three names were right and one of seven was wrong.
The rest passed for speech or music, or got no name.

[nvidia]: https://github.com/NVIDIA/NeMo-Speech.cpp/blob/v0.4.0/BENCHMARK.md
[user]: https://github.com/NVIDIA/NeMo-Speech.cpp/issues/107
[delay]: https://github.com/tucktuckg00se/MULTI/blob/e186a05c4d0e85f66f48394f70e3a66732896388/docs/m0/findings/S4-streaming-asr.md

## Start

Copy this folder to the computer and open a terminal in it. If Docker works only with `sudo` on your computer, enter `sudo -s`
first. Then every command in this file works as it is written, until you close the terminal.

With an NVIDIA graphics card, enter this first:

```sh
echo "COMPOSE_FILE=compose.yaml:compose.nvidia.yaml" >> .env
```

If you watch in another language than English, enter this first. The model for it knows 32 languages and regional variants, and
it makes fewer mistakes with pieces of 320 ms, which is what the 3 stands for.

```sh
echo "SUBTITLES_MODEL=nemotron-3.5" >> .env
echo "SUBTITLES_RIGHT_CONTEXT=3" >> .env
```

Then start everything:

```sh
./setup.sh
```

The script makes passwords and keeps them in the file `.env`, which only you can read. It downloads the programs and the two
models, starts both servers and shows what to enter on the TV. The first run downloads about 1.3 GB, and more for a graphics
card. From then on, the servers start whenever Docker starts, which is normally together with the computer.

## Connect a TV

At its end, `./setup.sh` shows an address, two ports, a password and a code. In accessibiliTV, open "Home computer" and then
"Connect a computer". The TV shows a picture for the camera of your phone, and you type everything there. After that, the TV
plays a short recorded speech to the computer and shows what it has understood.

The code works once and only for ten minutes. For another TV, or if you were too late, `./pair.sh` makes a new one.

Give the computer a fixed address in the settings of your router. Otherwise the TV may not find it again one day.

If another program already uses port 8080 or 8081, change the first of the two port numbers in `compose.yaml`, for example to
`"0.0.0.0:8090:8080"`, and run `./setup.sh` again.

## Check

- `docker compose ps` shows `healthy` for both servers when they work.
- `http://<address>:8080/ready`, opened on another device in your home, shows `"ready":true`.
- `docker compose run --rm subtitles doctor` lists the processor and, if the subtitles can use it, the graphics card.

This measures how fast your computer writes subtitles. If you chose another model, enter its name instead of `nemotron-en`.

```sh
docker compose run --rm subtitles bench asr /opt/speech.wav --model nemotron-en --mode stream --concurrency 1
```

`RTFx` says how many times faster than the speaker the computer is. Below 1 it cannot keep up. Above 2 it also has time for
other work.

When something does not work, `docker compose logs subtitles` and `docker compose logs localai` show the reason. When there is
no code for the TV, the answer of LocalAI tells why:

- `an invite code is required to register`: somebody else made the first account, which owns LocalAI. [Start over](#start-over).
- `invalid email or password`: the file `.env` is not the one that LocalAI was set up with. [Start over](#start-over).
- `too many requests`: wait a minute.
- `too many pending pairing codes`: wait ten minutes.

## Use Whisper instead

[WhisperLiveKit](https://github.com/QuentinFuxa/WhisperLiveKit) makes the subtitles with Whisper, which knows about a hundred
languages. In [the same test][delay], it got about 4 of 100 words wrong with music under the voice, where Nemotron got 9. But its
words settled later, typically after 0.6 to 1.3 seconds and now and then after several.

It needs an NVIDIA graphics card. On four processor cores, only the smallest model, `tiny`, kept up: now and then its words came
five seconds late, and some were wrong or missing. The next larger one, `base`, was more than 20 seconds behind within a minute.
Whisper downloads about 10 GB, which take 16 GB on the disk. This project has only tried the commands below in that way, with
these two models and without a card. The TV and Whisper do understand each other.

This starts it in place of Nemotron, with the same password:

```sh
docker compose stop subtitles
WLK_API_TOKEN="$(sed -n 's/^SUBTITLES_PASSWORD=//p' .env)" docker run --detach --name whisper --restart unless-stopped \
    --gpus all --publish 0.0.0.0:8000:8000 --env WLK_API_TOKEN --volume whisper-models:/root/.cache/huggingface/hub \
    ghcr.io/quentinfuxa/whisperlivekit:v0.2.29 --model large-v3-turbo --backend faster-whisper \
    --backend-policy localagreement --pcm-input --session-idle-timeout 0
```

Then choose "Whisper" on the page "Home computer" of accessibiliTV. `docker logs whisper` shows when something is wrong.

`./setup.sh` starts Nemotron again as well. To go back to it for good, choose "Nemotron" on the TV and enter this:

```sh
docker rm --force whisper
docker volume rm whisper-models
docker compose start subtitles
```

## Add a language model

accessibiliTV can use a language model that turns your wishes into settings, and that repairs or translates subtitles. This
computer can run one too. The TV reaches it with the same address, port and code as the names of sounds.

```sh
docker compose run --rm localai models install gemma-4-e2b-it-qat-q4_0
docker compose restart localai
```

This is what the small model did on three machines of GitHub, with four virtual processors and no graphics card:

- **A wish takes one to two minutes, and it often goes wrong.** The model did what was asked for in 7 of 12 cases. In most of the
  others, it said that it had changed something although it had not. accessibiliTV then says plainly that nothing was changed,
  so you can try again, use other words, or change the setting yourself.
- **Repairing a line of subtitles takes 1.3 to 2.5 seconds**, and the TV waits no longer than 2.5. On the slowest of the three,
  every fourth line came too late, and nearly every one while it also wrote the subtitles. accessibiliTV then shows the lines as
  they were heard, and says that the computer is too slow. The model put three or four of 8 misheard lines right, made another
  mistake out of one ("in the see" became "in the scene"), and left the 8 correct ones alone.
- **Translating a line takes about as long.** Of 16 lines, 14 were translated, and 2 stayed in English.

Anything else that keeps the processor busy slows it down a lot. With a graphics card, take `gemma-4-e4b-it`, which is larger
and understands more. Next to the subtitles, it is a tight fit on a card with 8 GB. This project has not tried it.

Any other server that speaks the OpenAI format works as well. [Ollama](https://ollama.com), for example, answers in the home
network on port 11434 when it is started with `OLLAMA_HOST=0.0.0.0:11434`. It has no password, so everybody in your home
network can use it.

## Update

Get the new version of this folder, keep your file `.env`, and run `./setup.sh` again. Passwords, models and connected TVs
stay. Nothing here updates itself.

## Start over

This makes new passwords, for example because a TV should no longer have access. The models stay, and every TV has to be
connected again. If you added lines to `.env` yourself, add them again before the last command.

```sh
docker compose down
docker volume rm accessibilitv-hub_localai-data
rm .env
./setup.sh
```

## Remove

This removes the servers, the models and the passwords:

```sh
docker compose down --volumes --rmi all
rm .env
```

If you changed to a graphics card after the first start, some parts from before are still there. Then enter
`docker compose --file compose.yaml down --volumes --rmi all` as well, before the last command.

Docker also keeps what it downloaded to build the image for the subtitles. `docker builder prune` frees that space. For other
programs it only means that their next build takes longer.

## What it keeps, and who can hear what

- **Your sound stays at home.** The TV sends it to this computer, and this computer sends it nowhere. It uses the internet to
  download programs and models. LocalAI also looks a few times a day whether its lists of models and engines have changed.
- **Sound and words are not kept.** LocalAI writes a sound to a temporary file and deletes it after the answer. What stays is
  its owner account, a list of the connected TVs, and when and how much they asked, but not what was said.
- **Others in your home network could listen in.** Sound, subtitles, wishes and passwords travel through it without encryption.
  Use this only in a network where you trust everybody.
- **Keep it out of the internet.** Do not forward its ports in your router, and do not put it on a rented server. Docker opens
  its ports past the firewall `ufw`.

## Who made the parts

The subtitles come from [NeMo-Speech.cpp](https://github.com/NVIDIA/NeMo-Speech.cpp) (Apache 2.0) with a Nemotron model (NVIDIA
Open Model License) and the voice detector Silero (MIT). The names of sounds come from
[LocalAI](https://github.com/mudler/LocalAI) (MIT) with [CED](https://huggingface.co/mudler/ced-gguf) from Xiaomi (Apache 2.0),
which was trained on Google's AudioSet.
