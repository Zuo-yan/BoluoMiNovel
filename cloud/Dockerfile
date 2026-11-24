FROM golang:1.26-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY *.go ./
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /boluomi .
RUN mkdir /sync-data && chown 65532:65532 /sync-data

FROM scratch
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build /boluomi /boluomi
COPY --from=build --chown=65532:65532 /sync-data /sync-data
ENV NOVEL_DB=/sync-data/novel.sqlite
ENV GOMEMLIMIT=80MiB
USER 65532:65532
EXPOSE 8080
ENTRYPOINT ["/boluomi"]
