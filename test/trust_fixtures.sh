#!/bin/bash
# Makes throw-away CAs and server certificates in /tmp/trustfx for TrustCheck.java
set -e
K=/usr/lib/jvm/java-8-openjdk-amd64/bin/keytool
D=/tmp/trustfx; rm -rf $D; mkdir -p $D; cd $D
P="-storepass changeit -keypass changeit -keyalg RSA -keysize 2048 -sigalg SHA256withRSA -validity 3650"
mkca() { $K -genkeypair -keystore $1.jks $P -alias ca -dname "CN=$1" -ext bc:c >/dev/null 2>&1; $K -exportcert -rfc -keystore $1.jks -storepass changeit -alias ca > $1.pem 2>/dev/null; }
mkleaf() { # name ca dn san
  $K -genkeypair -keystore $1.jks $P -alias leaf -dname "$3" >/dev/null 2>&1
  $K -certreq -keystore $1.jks -storepass changeit -alias leaf -file $1.csr 2>/dev/null
  if [ -n "$4" ]; then EXT="-ext $4"; else EXT=""; fi
  $K -gencert -keystore $2.jks -storepass changeit -alias ca -infile $1.csr -outfile $1.crt -rfc -validity 3650 -sigalg SHA256withRSA $EXT 2>/dev/null
  $K -importcert -keystore $1.jks -storepass changeit -alias ca -file $2.pem -noprompt >/dev/null 2>&1
  $K -importcert -keystore $1.jks -storepass changeit -alias leaf -file $1.crt >/dev/null 2>&1
  $K -exportcert -rfc -keystore $1.jks -storepass changeit -alias leaf > $1.leaf.pem 2>/dev/null
}
mkca ca1; mkca ca2
mkleaf good ca1 "CN=web.whatsapp.com" "san=dns:*.whatsapp.com,dns:whatsapp.com"
mkleaf wrongname ca1 "CN=evil.example" "san=dns:evil.example"
mkleaf untrusted ca2 "CN=web.whatsapp.com" "san=dns:web.whatsapp.com"
mkleaf cnonly ca1 "CN=web.whatsapp.com" ""
mkleaf cnonlymismatch ca1 "CN=other.example.com" ""
echo fixtures ok
