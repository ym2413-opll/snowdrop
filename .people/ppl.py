import collections

with open(input("KakaoTalk Log File: ").strip()) as f:
    lines = f.read().strip()

import re

# 1. 정규식 컴파일 (일반 스페이스로 교정 및 멀티라인·아스키 플래그 적용)
pattern = re.compile(
    r"^2026년 [0-9]{1,2}월 [0-9]{1,2}일 오[전후] [0-9]{1,2}:[0-9]{1,2}, ([0-9A-Za-z \:가-힣]{2,11}) : ",
    re.MULTILINE | re.ASCII
)

# 3. 그룹 매칭 결과 추출
matches = pattern.findall(lines)
# print(matches)

cc = collections.Counter(matches)

with open(input("File name: ").strip(), "wt") as f:
    f.write('\n'.join(f"{k}" for k, _ in sorted(cc.items(), key=lambda x: x[1], reverse=True)))

print('\n'.join(f"{k}" for k, _ in sorted(cc.items(), key=lambda x: x[1], reverse=True)))
