FROM ubuntu:24.04 AS build

RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
    cmake g++ libspdlog-dev make && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY . .
RUN test "$(grep -cF 'listen_addr.sin_addr.s_addr = INADDR_ANY;' src/main.cpp)" = 1 \
    && sed -i 's/listen_addr.sin_addr.s_addr = INADDR_ANY;/listen_addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);/' src/main.cpp \
    && cmake -S . -B /build -DCMAKE_BUILD_TYPE=Release \
    && cmake --build /build --target srtla_rec --parallel 2

FROM ubuntu:24.04
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
    libspdlog1.12 && rm -rf /var/lib/apt/lists/*
COPY --from=build /build/srtla_rec /usr/local/bin/srtla_rec
COPY --from=build /src/LICENSE /usr/share/doc/srtla-receiver/LICENSE
USER nobody
ENTRYPOINT ["/usr/local/bin/srtla_rec"]
