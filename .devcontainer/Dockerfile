# The image of the dev container: the Java image of dan-petty/devtools, with the command-line tools of the
# Android SDK. Gradle then gets the other parts of the SDK, in the versions that the project asks for.
FROM ghcr.io/dan-petty/devtools/java:1.26.1@sha256:d1f298a6b4cf8f332d4b518262b572cce22ef3acc8b5d1876dc64eb5c0a6bfc4

# CI checks the scripts with shellcheck.
RUN apt-get update \
    && apt-get install -y --no-install-recommends shellcheck \
    && rm -rf /var/lib/apt/lists/*

# The install of platform-tools (adb) accepts the license of the Android SDK and writes that into the SDK.
# Gradle needs this to get the other parts. The SDK is below the home folder, because the dev container gives
# only this folder to the user when the UID on the computer is not 1000.
ENV ANDROID_HOME=/home/vscode/Android/Sdk
ENV PATH=$PATH:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools
RUN curl --fail --silent --show-error --location --output /tmp/tools.zip \
        https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip \
    && echo "c71a5ad028f8cd0ed744b0876beb0007f93d082a7ba3e215685bb2b6420da9d3  /tmp/tools.zip" | sha256sum --check \
    && unzip -q /tmp/tools.zip -d /tmp \
    && mkdir -p "$ANDROID_HOME/cmdline-tools" \
    && mv /tmp/cmdline-tools "$ANDROID_HOME/cmdline-tools/latest" \
    && android --no-metrics sdk install platform-tools \
    && test -s "$ANDROID_HOME/licenses/android-sdk-license" \
    && chown -R vscode:vscode /home/vscode/Android \
    && rm -rf /tmp/tools.zip /root/.android /root/.cache
