# ResourcepackBuilder

Purpur/Paper 1.21.8용 다중 리소스팩 빌드·배포 플러그인입니다.

한 플러그인에서 여러 리소스팩을 ZIP으로 빌드하고, 플레이어에게 직접 보내거나 Dropbox에 자동 업로드할 수 있습니다. 내장 HTTP 서버는 로컬 ZIP 전송과 Dropbox 리다이렉트를 제공하며 Minecraft 서버와 함께 켜지고 꺼집니다.

## 주요 기능

- 여러 리소스팩 독립 관리 및 ZIP 빌드
- 팩별 UUID, SHA-1, 크기와 빌드 시각 자동 관리
- 서버 직접 전송 또는 Dropbox 리다이렉트 전송
- 빌드 직후 Dropbox 자동 업로드
- 150 MiB 초과 파일의 Dropbox 분할 업로드
- Dropbox 공유 링크 자동 생성 및 재사용
- 특정 플레이어, 전체 플레이어, 접속 플레이어에게 팩 전송
- 공인 IPv4 자동 감지와 커스텀 공개 URL 지원
- 모든 명령어 Tab 자동완성
- `/resourcepackbuilder`, `/rb` 명령어 지원

## 요구 사항

- Java 21 이상
- Paper 또는 Purpur 1.21.8
- 외부 접속에 사용할 HTTP 포트의 포트포워딩 및 방화벽 허용
- Dropbox 기능 사용 시 Dropbox API 앱

## 설치

1. Releases에서 최신 `ResourcepackBuilder-*.jar`를 다운로드합니다.
2. 서버의 `plugins` 폴더에 JAR을 넣습니다.
3. 서버를 시작합니다.
4. 생성된 `plugins/ResourcepackBuilder/config.yml`을 설정합니다.
5. `plugins/ResourcepackBuilder/resourcepacks/<팩이름>/`에 리소스팩 원본을 넣습니다.

## 폴더 구조

```text
plugins/ResourcepackBuilder/
├─ config.yml
├─ packs.yml                    # 플러그인이 자동 관리하는 메타데이터
├─ resourcepacks/
│  ├─ test/
│  │  ├─ pack.mcmeta
│  │  ├─ pack.png
│  │  └─ assets/
│  └─ lobby/
└─ builds/
   ├─ test.zip
   └─ lobby.zip
```

팩 이름에는 영문자, 숫자, `.`, `_`, `-`만 사용할 수 있습니다. `pack.mcmeta`는 팩 폴더 바로 아래에 있어야 합니다.

## 기본 설정

```yaml
web-server:
  enabled: true
  bind-address: "0.0.0.0"
  port: 8080
  public-base-url: ""

delivery:
  default-mode: "dropbox"
  required: true
  prompt: "서버 리소스팩을 적용해야 접속할 수 있습니다."
  send-on-join-pack: ""
  send-on-join-delay-ticks: 1

dropbox:
  enabled: false
  upload-after-build: true
  app-key: ""
  app-secret: ""
  refresh-token: ""
  access-token: ""
  destination-folder: "/resourcepacks"
  chunk-size-mib: 8
```

`public-base-url`을 비워두면 시작 후 공인 IPv4를 자동 감지하고 `port`와 조합합니다. 도메인, HTTPS, 리버스 프록시 또는 다른 외부 포트를 사용할 때만 전체 주소를 직접 입력합니다.

```yaml
public-base-url: "https://packs.example.com"
```

## 명령어

모든 명령어는 OP 또는 `resourcepackbuilder.admin` 권한이 필요합니다. `/resourcepackbuilder` 대신 `/rb`를 사용할 수 있고 모든 인자는 Tab 자동완성을 지원합니다.

### 팩 하나 빌드

```text
/rb build <팩이름>
```

```text
/rb build test
```

결과물은 `plugins/ResourcepackBuilder/builds/test.zip`에 생성됩니다. `dropbox.enabled`와 `dropbox.upload-after-build`가 모두 `true`이면 빌드 직후 같은 이름으로 Dropbox에도 업로드합니다.

### 모든 팩 빌드

```text
/rb buildall
```

`resourcepacks` 폴더 안의 모든 팩을 순서대로 빌드합니다. 자동 업로드가 활성화되어 있으면 각 결과물도 순서대로 업로드합니다.

### Dropbox 수동 업로드

```text
/rb upload <팩이름>
```

```text
/rb upload test
```

이미 빌드된 ZIP을 Dropbox의 같은 경로에 덮어씁니다. ZIP이 없다면 먼저 `/rb build test`를 실행해야 합니다.

### 플레이어에게 팩 전송

```text
/rb send <팩이름> [플레이어|all] [local|dropbox]
```

```text
/rb send test
/rb send test Steve dropbox
/rb send test all dropbox
/rb send test all local
```

- `local`: Minecraft 서버가 ZIP 전체를 직접 전송합니다.
- `dropbox`: 서버는 작은 HTTP 리다이렉트만 보내고 Dropbox가 ZIP을 전송합니다.
- 플레이어를 생략하면 플레이어가 직접 실행한 경우 자기 자신에게 보냅니다.
- 방식을 생략하면 `delivery.default-mode`를 사용합니다.

### Dropbox 링크 수동 등록 및 제거

```text
/rb link <팩이름> <Dropbox 직접 다운로드 URL>
/rb unlink <팩이름>
```

```text
/rb link test https://www.dropbox.com/scl/fi/.../test.zip?dl=1
/rb unlink test
```

`unlink`는 Dropbox 파일이나 로컬 ZIP을 삭제하지 않고 플러그인에 저장된 Dropbox 경로와 URL만 지웁니다.

### 목록 및 상세정보

```text
/rb list
/rb info <팩이름>
```

```text
/rb info test
```

`info`는 UUID, ZIP 크기, SHA-1, 마지막 빌드 시각, 로컬 주소, 리다이렉트 주소와 Dropbox 주소를 표시합니다.

### 설정 다시 불러오기

```text
/rb reload
```

설정과 HTTP 서버를 다시 불러옵니다. 기존 HTTP 서버를 정상 종료한 뒤 변경된 bind 주소와 포트로 다시 시작합니다.

### 도움말

```text
/rb help
```

## 접속 시 자동 전송

```yaml
delivery:
  default-mode: "dropbox"
  required: true
  send-on-join-pack: "test"
  send-on-join-delay-ticks: 1
```

- `send-on-join-pack: "test"`: 접속한 플레이어에게 `test` 팩을 보냅니다.
- `send-on-join-pack: ""`: 접속 시 자동 전송을 끕니다.
- `required: true`: 팩을 거절하면 접속할 수 없습니다.

## 고정 리다이렉트 주소

내장 HTTP 서버가 제공하는 주소는 다음과 같습니다.

```text
http://PUBLIC-IP:PORT/packs/<팩이름>.zip       # 서버가 직접 전송
http://PUBLIC-IP:PORT/redirect/<팩이름>.zip    # 브라우저용 Dropbox 302 리다이렉트
http://PUBLIC-IP:PORT/health                   # 상태 확인
```

Minecraft 1.21.8은 HTTP에서 HTTPS로 바뀌는 리다이렉트를 따라가지 않습니다. `public-base-url`이 HTTP라면 `server.properties`에는 `packs.yml`에 기록된 Dropbox HTTPS 주소를 직접 넣어야 합니다. 같은 Dropbox 경로를 덮어쓰므로 공유 주소는 유지됩니다.

```properties
resource-pack=https://www.dropbox.com/scl/fi/.../test.zip?rlkey=...&dl=1
resource-pack-sha1=
require-resource-pack=true
```

같은 Dropbox 주소의 ZIP이 계속 바뀌므로 `server.properties`의 SHA-1은 비워둡니다. `/rb send ... dropbox`도 Dropbox HTTPS 주소를 직접 전송하며, 현재 빌드의 실제 SHA-1과 고정 UUID를 함께 넣습니다. `public-base-url` 자체가 신뢰할 수 있는 HTTPS라면 `/redirect/<팩이름>.zip`도 Minecraft에서 사용할 수 있습니다.

## `packs.yml`

`packs.yml`은 사용자가 설정하는 파일이 아니라 플러그인이 자동 관리하는 팩별 메타데이터입니다.

```yaml
packs:
  test:
    uuid: 00000000-0000-0000-0000-000000000000
    sha1: 0123456789abcdef0123456789abcdef01234567
    size: 12345678
    built-at: 0
    dropbox:
      path: /resourcepacks/test.zip
      url: https://www.dropbox.com/...?dl=1
```

UUID, SHA-1, 파일 크기, 빌드 시각과 Dropbox 정보를 저장합니다. 삭제하면 팩 UUID와 Dropbox 링크가 초기화되므로 직접 수정하거나 삭제하지 않는 것이 좋습니다.

## Dropbox 설정

Dropbox App Console에서 API 앱을 만들고 가능하면 `App Folder` 접근만 허용합니다. 다음 권한이 필요합니다.

```text
files.content.write
files.metadata.read
sharing.read
sharing.write
```

장기 자동 운용에는 `app-key`, `app-secret`, `refresh-token`을 사용합니다. `access-token`은 빠른 테스트에 사용할 수 있지만 짧은 시간 후 만료됩니다.

```yaml
dropbox:
  enabled: true
  upload-after-build: true
  app-key: "..."
  app-secret: "..."
  refresh-token: "..."
  access-token: ""
  destination-folder: "/resourcepacks"
  chunk-size-mib: 8
```

150 MiB 이하는 일반 업로드를 사용하고, 그보다 큰 ZIP은 Dropbox upload session으로 자동 분할 업로드합니다. 완료 후 공유 링크를 생성하거나 기존 링크를 조회하여 `packs.yml`에 저장합니다.

토큰과 앱 시크릿은 채팅, 로그, 스크린샷 또는 공개 Git 저장소에 올리지 마세요.

## 소스 빌드

Maven과 Java 21이 필요합니다.

```shell
mvn clean package
```

결과물:

```text
target/ResourcepackBuilder-1.0.1.jar
```

개발 서버 폴더 안의 소스를 바로 다시 빌드하고 설치할 때는 포함된 PowerShell 스크립트를 사용할 수 있습니다.

```powershell
.\ResourcepackBuilder\build.ps1
```

## 라이선스

MIT License
