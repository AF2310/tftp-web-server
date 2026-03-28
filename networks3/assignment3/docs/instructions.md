

##  start the server (terminal 1)
open command prompt if in windows run the following commands

```bat
cd /d c:\Users\moner\networks3\assignment3
if not exist public\read mkdir public\read
if not exist public\write mkdir public\write
copy /Y assets\2kb.png public\read\2kb.png
if exist public\write\test_upload.txt del /Q public\write\test_upload.txt
javac -d . server\TFTPServer.java
java -cp . assignment3.TFTPServer 4096 public/read/ public/write/
```

check if port is busy and kill previous running process if it is

```bat
netstat -aon | findstr :4096
taskkill /PID <PID number> /F
```

## run retransmission tests (terminal 2)

```bat
cd /d c:\Users\moner\networks3\assignment3
set "PYTHONUTF8=0"
set "PYTHONIOENCODING=utf-8"
if exist public\write\test_upload.txt del /Q public\write\test_upload.txt
py -3 tests\retransmission\test_tftp.py
```

when successful:
rrq no ack retransmission: pass
ect ect
```

## create key error responces in second terminal while server is running in another 

run after server is listening.

### error code 1: file not found

```bat
py -3 -c "import socket,struct;s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM);s.settimeout(5);p=struct.pack('!H',1)+b'nosuchfile.pdf\x00octet\x00';s.sendto(p,('127.0.0.1',4096));print(s.recvfrom(516)[0])"
```

 code 1 `file not found`

### error code 6: file already exists

```bat
copy /Y assets\test_upload.txt public\write\test_upload.txt
py -3 -c "import socket,struct;s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM);s.settimeout(5);p=struct.pack('!H',2)+b'test_upload.txt\x00octet\x00';s.sendto(p,('127.0.0.1',4096));print(s.recvfrom(516)[0])"
```

code 6 `file already exists`

### error code 0: invalid file type

```bat
py -3 -c "import socket,struct;s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM);s.settimeout(5);p=struct.pack('!H',2)+b'bad.exe\x00octet\x00';s.sendto(p,('127.0.0.1',4096));print(s.recvfrom(516)[0])"
```

 code 0, message `invalid file type`

### error code 0: transfer timeout

this is shown by the retransmission test when retries are exhausted.

 code 0, message `transfer timeout`

### error code 2: access violation

depends on permissions. if your server returns code 2 on access failures, capture that packet in wireshark
## upload extensions 

allowed extensions: `.txt`, `.pdf`, `.doc`, `.docx`, `.jpg`, `.png`
size limits: min `1` byte, max `10 MB`
invalid extension -> error code `0`, message `invalid file type`
too large -> error code `0`, message `file exceeds size limit`
