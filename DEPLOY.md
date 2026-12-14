# 눈꽃편지 (Snowdrop) GCP Compute Engine SSH 배포·운영 가이드

로컬 PC에 `gcloud` CLI나 빌드 도구를 쓰지 않고, **GCP 웹 콘솔의 Compute Engine SSH 창 안에서 처음부터 끝까지** 빌드·배포·갱신하는 전체 절차입니다.

---

## 0. GCP 콘솔에서 VM 만들기 (사전 1회)

GCP 콘솔 → **Compute Engine → VM 인스턴스 → 인스턴스 만들기**에서 아래 항목만 맞춰 생성하세요.

- **머신 구성**: `e2-medium` (vCPU 2, 메모리 4GB) 권장 (`e2-small` 2GB를 쓸 경우 아래 2단계의 **스왑 4GB 설정이 필수**입니다)
- **부팅 디스크**: `Ubuntu 24.04 LTS`, 크기 `20GB` 이상
- **방화벽**: **`HTTP 트래픽 허용`**, **`HTTPS 트래픽 허용`** 모두 체크
- 생성 후 **VPC 네트워크 → IP 주소**에서 이 VM의 외부 IP를 **고정(Static)**으로 변경해 두세요.

이후 VM 목록에서 **`SSH`** 버튼을 눌러 브라우저 SSH 창을 엽니다. 아래부터는 **모두 이 SSH 창 안에서** 실행합니다.

---

## 1. 스왑(Swap) 메모리 설정 (메모리 부족 방지)

Kotlin/Wasm(`wasmJs`) + Webpack 빌드 시 메모리를 꽤 쓰므로, 4GB 스왑을 먼저 잡아두면 안정적입니다.

```bash
sudo fallocate -l 4G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
free -h
```

---

## 2. 필수 패키지 설치 (JDK 21, Git, SQLite, Caddy)

```bash
sudo apt-get update
sudo apt-get install -y openjdk-21-jdk-headless git sqlite3 curl debian-keyring debian-archive-keyring apt-transport-https

curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | sudo gpg --dearmor -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' | sudo tee /etc/apt/sources.list.d/caddy-stable.list
sudo apt-get update
sudo apt-get install -y caddy

java -version
```

---

## 3. 소스 코드 준비 및 빌드

### ① 디렉터리 준비 및 소스 가져오기
Git 저장소에 올려두었다면 `git clone`을 사용하세요. (저장소가 없다면 브라우저 SSH 창 우측 상단의 **⚙ 설정 → 파일 업로드**로 프로젝트 압축 파일을 올린 뒤 `/opt/snowdrop-src`에 풀면 됩니다.)

```bash
sudo mkdir -p /opt/snowdrop-src /opt/snowdrop/data /opt/snowdrop/.people
sudo chown -R "$USER":"$USER" /opt/snowdrop-src /opt/snowdrop

cd /opt/snowdrop-src
git clone <내_저장소_URL> .
```

### ② BGM 대상 명단(`.people/ba.txt`) 확인
`.people/ba.txt`가 저장소에 포함되어 있지 않다면 아래처럼 직접 만들거나 SSH 파일 업로드로 올린 뒤 옮겨 주세요.

```bash
ls -la /opt/snowdrop-src/.people/ba.txt
# 없으면 직접 생성:
# nano /opt/snowdrop/.people/ba.txt
```
저장소에 `.people/ba.txt`가 있다면 운영 경로로 복사합니다:
```bash
cp /opt/snowdrop-src/.people/ba.txt /opt/snowdrop/.people/ba.txt
```

### ③ VM 내부에서 단일 실행 JAR 빌드
```bash
cd /opt/snowdrop-src
chmod +x ./gradlew
./gradlew :server:build --no-daemon -Dorg.gradle.jvmargs="-Xmx1536m"
```
빌드가 끝나면 실행 파일을 운영 폴더로 복사합니다:
```bash
cp /opt/snowdrop-src/server/build/libs/server-all.jar /opt/snowdrop/server-all.jar
```

---

## 4. `systemd` 서비스 등록 및 실행

### ① 전용 실행 계정 생성 및 권한 정리
```bash
sudo useradd -r -s /usr/sbin/nologin snowdrop || true
sudo chown -R snowdrop:snowdrop /opt/snowdrop
```

### ② 서비스 파일 작성
먼저 **도메인(또는 무료 DuckDNS)을 연결해 HTTPS로 쓸지**, **도메인 없이 외부 IP(HTTP)로만 쓸지**에 따라 `SNOWDROP_SECURE_COOKIE` 값을 정합니다.
- HTTPS 사용(권장): `SNOWDROP_SECURE_COOKIE=true`
- 도메인 없이 `http://<외부_IP>`만 사용: `SNOWDROP_SECURE_COOKIE=false`

아래 명령으로 관리자 계정 환경변수 파일(`/etc/snowdrop.env`, 권한 `600`)과 서비스 파일을 작성합니다 (관리자 ID와 비밀번호는 원하는 값으로 바꾸세요):

```bash
sudo tee /etc/snowdrop.env > /dev/null <<'EOF'
SNOWDROP_ADMIN_ID=원하는_관리자_ID
SNOWDROP_ADMIN_PASSWORD=충분히_긴_비밀번호
SNOWDROP_GEMINI_API_KEY=선택_Gemini_API_키
EOF
sudo chmod 600 /etc/snowdrop.env
sudo chown root:root /etc/snowdrop.env

sudo tee /etc/systemd/system/snowdrop.service > /dev/null <<'EOF'
[Unit]
Description=Snowdrop Christmas Rolling Paper
After=network.target

[Service]
Type=simple
User=snowdrop
WorkingDirectory=/opt/snowdrop
Environment=SNOWDROP_HOST=127.0.0.1
Environment=SNOWDROP_PORT=8080
Environment=SNOWDROP_DB_PATH=/opt/snowdrop/data/snowdrop.db
Environment=SNOWDROP_BA_LIST_PATH=/opt/snowdrop/.people/ba.txt
Environment=SNOWDROP_SECURE_COOKIE=true
EnvironmentFile=-/etc/snowdrop.env
ExecStart=/usr/bin/java -Xms256m -Xmx768m -jar /opt/snowdrop/server-all.jar
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
EOF
```

> **참고**: `/etc/snowdrop.env`를 만들지 않고 실행하면 예측 불가한 최초 관리자 계정이 자동 생성되어 `/opt/snowdrop/data/initial-admin.txt`와 `journalctl` 로그에 출력됩니다. 확인 후 `initial-admin.txt`는 삭제하세요.

### ③ 서비스 시작 및 확인
```bash
sudo systemctl daemon-reload
sudo systemctl enable --now snowdrop
sudo systemctl status snowdrop --no-pager
```
문제가 없다면 `Active: active (running)`이 표시됩니다. 로그를 보려면:
```bash
sudo journalctl -u snowdrop -n 50 --no-pager
```

---

## 5. 웹 접속 설정 (Caddy)

### 방법 A. 도메인이 없지만 HTTPS를 쓰고 싶을 때 (무료 DuckDNS, 권장)
1. [DuckDNS](https://www.duckdns.org)에서 무료 주소(예: `my-snowdrop.duckdns.org`)를 만들고 GCP VM의 고정 외부 IP를 입력합니다.
2. `/etc/caddy/Caddyfile`을 작성하고 Caddy를 다시 불러옵니다:
   ```bash
   sudo tee /etc/caddy/Caddyfile > /dev/null <<'EOF'
   my-snowdrop.duckdns.org {
       reverse_proxy 127.0.0.1:8080
   }
   EOF
   sudo systemctl reload caddy
   ```
3. 잠시 후 `https://my-snowdrop.duckdns.org`로 접속하면 Let's Encrypt 인증서가 자동 적용됩니다.

### 방법 B. 도메인 없이 외부 IP로 HTTP 직접 접속할 때 (임시용, 비권장)
1. 4단계의 `/etc/systemd/system/snowdrop.service`에서 반드시 **`SNOWDROP_SECURE_COOKIE=false`**로 설정한 뒤 재시작합니다:
   ```bash
   sudo sed -i 's/SNOWDROP_SECURE_COOKIE=true/SNOWDROP_SECURE_COOKIE=false/' /etc/systemd/system/snowdrop.service
   sudo systemctl daemon-reload
   sudo systemctl restart snowdrop
   ```
2. `/etc/caddy/Caddyfile`을 아래처럼 설정합니다:
   ```bash
   sudo tee /etc/caddy/Caddyfile > /dev/null <<'EOF'
   :80 {
       reverse_proxy 127.0.0.1:8080
   }
   EOF
   sudo systemctl reload caddy
   ```
3. 이제 `http://<VM_고정_외부_IP>`로 접속할 수 있습니다. (단, HTTP에서는 비밀번호와 쿠키가 암호화되지 않으며 일부 브라우저에서 클립보드 복사 버튼이 제한될 수 있습니다.)

---

## 6. SSH 창에서 업데이트하는 방법

### ① 빠른 업데이트: 로컬 PC에서 빌드 후 JAR만 VM에 전송 (권장)
VM(2코어)에서 매번 `wasmJs`와 서버를 다시 빌드하면 시간이 오래 걸리고 `git pull` 시 정적 파일 충돌이 날 수 있습니다. 로컬 PC에서 `server-all.jar`만 빌드해 올리면 VM 빌드 없이 **수 초 만에** 반영됩니다.

1. **로컬 PC (Windows PowerShell)에서 단일 실행 JAR 빌드**
   (`--no-daemon`을 빼면 Gradle 데몬이 유지되어 반복 빌드가 훨씬 빠릅니다.)
   ```powershell
   # 기본 java가 JDK 21이 아닌 경우에만 설정
   $env:JAVA_HOME = "C:\Users\AlphaGot\.jdks\temurin-21.0.9"
   $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

   .\gradlew.bat :server:shadowJar
   ```
   생성 파일: `server\build\libs\server-all.jar`

2. **생성된 `server-all.jar`를 VM에 업로드**
   - **방법 A (브라우저 SSH 창 — CLI 불필요)**: 브라우저 SSH 창 우측 상단의 **⚙ 설정 → 파일 업로드**로 `server\build\libs\server-all.jar`를 올립니다. (자동으로 `~/server-all.jar`에 저장됩니다.)
   - **방법 B (`gcloud compute scp` 사용 시)**:
     ```powershell
     gcloud compute scp server\build\libs\server-all.jar snowdrop:~/server-all.jar --zone=asia-northeast3-c
     ```
     *(VM 이름·존이 다르면 `<VM_이름>`, `--zone=<존>`에 맞게 바꾸세요.)*

3. **VM SSH 창에서 DB 백업 후 교체·재시작**
   ```bash
   sudo sqlite3 /opt/snowdrop/data/snowdrop.db ".backup '/opt/snowdrop/data/backup-$(date +%Y%m%d-%H%M%S).db'"
   sudo mv ~/server-all.jar /opt/snowdrop/server-all.jar
   sudo chown snowdrop:snowdrop /opt/snowdrop/server-all.jar
   sudo systemctl restart snowdrop
   sudo systemctl status snowdrop --no-pager
   ```

### ② VM 내부에서 Git pull 후 직접 재빌드할 때 (기존 DB 유지)
SSH 창에서 아래 순서대로 실행하면 기존 계정·세션·롤링 페이퍼를 유지한 채 안전하게 새 버전으로 교체됩니다. (`:server:build` 대신 `:server:shadowJar`만 실행하면 불필요한 `tar`/`zip` 패키징을 건너뛰어 더 빠릅니다.)

```bash
# 1) 업데이트 전 SQLite DB 백업
sudo sqlite3 /opt/snowdrop/data/snowdrop.db ".backup '/opt/snowdrop/data/backup-$(date +%Y%m%d-%H%M%S).db'"

# 2) 최신 코드 받기 및 재빌드
cd /opt/snowdrop-src
git pull
./gradlew :server:shadowJar --no-daemon -Dorg.gradle.jvmargs="-Xmx1536m"

# 3) 새 JAR 안전 교체(임시 경로 경유) 및 서버 재시작
cp /opt/snowdrop-src/server/build/libs/server-all.jar /tmp/server-all.jar
sudo mv /tmp/server-all.jar /opt/snowdrop/server-all.jar
sudo chown snowdrop:snowdrop /opt/snowdrop/server-all.jar
sudo systemctl restart snowdrop
sudo systemctl status snowdrop --no-pager
```

### ③ `.people/ba.txt` (BGM 명단)만 바꿀 때
재빌드 없이 파일만 바꾸고 서비스를 재시작하면 됩니다.

```bash
sudo nano /opt/snowdrop/.people/ba.txt
sudo chown snowdrop:snowdrop /opt/snowdrop/.people/ba.txt
sudo systemctl restart snowdrop
```

### ④ 업데이트 중 문제 발생 시 이전 버전으로 되돌리기
백업해 둔 DB를 복원하거나 이전 커밋으로 `git checkout` 후 다시 빌드하면 됩니다:
```bash
sudo systemctl stop snowdrop
sudo cp /opt/snowdrop/data/backup-YYYYMMDD-HHMMSS.db /opt/snowdrop/data/snowdrop.db
sudo rm -f /opt/snowdrop/data/snowdrop.db-wal /opt/snowdrop/data/snowdrop.db-shm
sudo chown snowdrop:snowdrop /opt/snowdrop/data/snowdrop.db
sudo systemctl start snowdrop
```

---

## 7. 환경변수 전체 요약

| 환경변수 | 기본값 | 설명 |
|---|---|---|
| `SNOWDROP_HOST` | `127.0.0.1` | Caddy 뒤에서는 `127.0.0.1` 유지 |
| `SNOWDROP_PORT` | `8080` | Ktor 서버 포트 |
| `SNOWDROP_DB_PATH` | `data/snowdrop.db` | SQLite DB 경로 |
| `SNOWDROP_BA_LIST_PATH` | `.people/ba.txt` | 전용 BGM(`HwuRvtu6HlQ`) 대상 이름 목록 경로 |
| `SNOWDROP_SECURE_COOKIE` | `false` | HTTPS 환경이면 `true`, HTTP(IP 직접 접속)면 `false` |
| `SNOWDROP_ADMIN_ID` | 자동 생성 | 최초 기동 시 생성할 관리자 ID |
| `SNOWDROP_ADMIN_PASSWORD` | 자동 생성 | 최초 기동 시 생성할 관리자 비밀번호 |
| `SNOWDROP_GEMINI_API_KEY` | 미설정 | Gemini 자동 욕설/부적절 내용 검사용 API 키 (`GEMINI_API_KEY`도 인식) |
| `SNOWDROP_GEMINI_MODEL` | `gemini-2.5-flash` | 자동 검사에 사용할 Gemini 모델 ID |
