# Builds Skiko's desktop (AWT) jars for Linux x64 and arm64, natively on each.
#
# The old distribution is the point: a native library asks for the glibc of the machine it was linked on,
# and this one has to start wherever JetBrains' does. This is skiko/docker/linux-compat without what only
# Android, Kotlin/Native and tests on a screen need. amethyst/check-native.sh verifies the result.
FROM amazonlinux:2

RUN yum install -y tar xz gzip zip unzip git findutils which \
        gcc10 gcc10-c++ gcc10-binutils make \
        fontconfig-devel freetype-devel \
        mesa-libGL-devel mesa-libEGL-devel mesa-libGLU-devel libglvnd-devel \
        libX11-devel libXrandr-devel libXext-devel libXrender-devel libXfixes-devel libXdamage-devel \
        dbus-devel && \
    ln -sf /usr/bin/gcc10-gcc /usr/bin/gcc && \
    ln -sf /usr/bin/gcc10-g++ /usr/bin/g++ && \
    ln -sf /usr/bin/gcc10-ar /usr/bin/ar && \
    ln -sf /usr/bin/gcc10-nm /usr/bin/nm && \
    yum clean all

COPY --from=amazoncorretto:21-al2-jdk /usr/lib/jvm/java-21-amazon-corretto /opt/jdk
ENV JAVA_HOME=/opt/jdk PATH=/opt/jdk/bin:$PATH LANG=en_US.UTF-8 LC_ALL=en_US.UTF-8
