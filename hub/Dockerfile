# NVIDIA publishes NeMo-Speech.cpp only as archives. This puts release 0.4.0 into an image.

FROM python:3.13.18-slim-trixie@sha256:8ecf205d1da0963036b80808e1d91b2a92c6eb305ecf9e663b5b4934e33d0f1f AS downloads
RUN apt-get update && apt-get install --yes --no-install-recommends curl
WORKDIR /downloads

ARG TARGETARCH
ARG BACKEND=cpu
RUN case "$TARGETARCH-$BACKEND" in \
        amd64-cpu) build=linux-x86_64-cpu sum=1cb7836283671914dc3148dba30ddf56a213a02309db26441856643fa4e82739 ;; \
        arm64-cpu) build=linux-aarch64-cpu sum=e8d6b3bf345ff29b2d635429782db5dc1fd47ff54161ec0b1014f9ec26ff7996 ;; \
        amd64-cuda) build=linux-x86_64-cuda sum=09197f337c7b9c93fc1c107f558e2cf49a0828ddd233aac4d26389fd1e0bd399 ;; \
        *) echo "This image cannot be built for '$TARGETARCH' with '$BACKEND'." >&2; exit 1 ;; \
    esac \
    && curl --fail --silent --show-error --location --retry 5 --retry-all-errors --output release.tar.gz \
        "https://github.com/NVIDIA/NeMo-Speech.cpp/releases/download/v0.4.0/nemo-speech-0.4.0-$build.tar.gz" \
    && echo "$sum  release.tar.gz" | sha256sum --check \
    && mkdir nemo-speech \
    && tar --extract --file release.tar.gz --directory nemo-speech --strip-components 1

# silero.gguf notices when somebody stops speaking. NVIDIA's converter makes it from the weights that whisper.cpp
# publishes, because its other source needs all of PyTorch. speech.wav is a short recording for the speed test.
RUN nemo=https://raw.githubusercontent.com/NVIDIA/NeMo-Speech.cpp/0ebf18b708e45a699177cb90814f81217eb0e598 \
    && whisper=https://raw.githubusercontent.com/ggml-org/whisper.cpp/96ec4d9823e9d0211944172da35f9f29134af990 \
    && curl --fail --fail-early --silent --show-error --retry 5 --retry-all-errors \
        --output vad.py "$nemo/conversion/vad.py" \
        --output speech.wav "$nemo/test_files/asr/wav/test/jfk.wav" \
        --output silero.bin "$whisper/models/for-tests-silero-v6.2.0-ggml.bin" \
    && pip install --no-cache-dir gguf==0.19.0 numpy==2.5.5 \
    && printf '%s  %s\n' \
        622460be6688bbd1ecdefc874a6216348dfb737b793b4cc08bf1aee55a10e1ac vad.py \
        59dfb9a4acb36fe2a2affc14bacbee2920ff435cb13cc314a08c13f66ba7860e speech.wav \
        2aa269b785eeb53a82983a20501ddf7c1d9c48e33ab63a41391ac6c9f7fb6987 silero.bin \
        | sha256sum --check \
    && python -c "from pathlib import Path; import vad; vad.convert(Path('silero.gguf'), whisper_ggml=Path('silero.bin'))" \
    && echo "7adbffd75f1de85b20a03c1c8960f2c43d8129995f0581b1c1804d50e39cb661  silero.gguf" | sha256sum --check

FROM debian:trixie-20261218-slim@sha256:faa19aad47c2bab02ff384beff2e98af8a452d6a089015a639b502e123d48979
# The program calls curl to download its model.
RUN apt-get update \
    && apt-get install --yes --no-install-recommends ca-certificates curl \
    && rm -r /var/lib/apt/lists/* \
    && useradd --system speech \
    && install --directory --owner speech /models
COPY --from=downloads /downloads/nemo-speech /opt/nemo-speech
COPY --from=downloads /downloads/silero.gguf /downloads/speech.wav /opt/
ENV PATH="/opt/nemo-speech/bin:$PATH" NEMO_SPEECH_MODEL_DIR=/models
USER speech
ENTRYPOINT ["nemo-speech"]
