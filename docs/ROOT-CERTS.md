# Bundled root certificates

RevivedWA first asks the phone's own certificate store to validate WhatsApp's server certificate. If that fails
(old Android versions lack newer roots), it tries the root certificates bundled in `res/raw/root_ca_NN.crt`.
A certificate is accepted if EITHER store validates the chain, and its host name must match.

Files must be numbered `root_ca_01.crt`, `root_ca_02.crt`, ... without gaps (DER or PEM, one certificate per file).

| File | Certificate | SHA-256 fingerprint | Expires |
|---|---|---|---|
| root_ca_01.crt | DigiCert Global Root G2 | CB:3C:CB:B7:60:31:E5:E0:13:8F:8D:D3:9A:23:F9:DE:47:FF:C3:5E:43:C1:14:4C:EA:27:D4:6A:5A:B1:CB:5F | 2038-01-15 |
| root_ca_02.crt | DigiCert Global Root CA | 43:48:A0:E9:44:4C:78:CB:26:5E:05:8D:5E:89:44:B4:D8:4F:96:62:BD:26:DB:25:7F:89:34:A4:43:C7:01:61 | 2031-11-10 |
| root_ca_03.crt | DigiCert High Assurance EV Root CA | 74:31:E5:F4:C3:C1:CE:46:90:77:4F:0B:61:E0:54:40:88:3B:A9:A0:1E:D0:0B:A6:AB:D7:80:6E:D3:B1:18:CF | 2031-11-10 |
| root_ca_04.crt | DigiCert Global Root G3 (ECC) | 31:AD:66:48:F8:10:41:38:C7:38:F3:9E:A4:32:01:33:39:3E:3A:18:CC:02:29:6E:F9:7C:2A:C9:EF:67:31:D0 | 2038-01-15 |

These four were chosen because WhatsApp/Facebook certificates have chained to DigiCert. Confirm against the
chain the servers send today, with the commands below, and add or remove files as needed.

## 1. See which root signs each server

```sh
for h in web.whatsapp.com mmg.whatsapp.net pps.whatsapp.net; do
  echo "== $h"
  openssl s_client -connect $h:443 -servername $h -showcerts </dev/null 2>/dev/null \
    | sed -n '/^ [0-9] s:/p;/^   i:/p;/Verif/p'
done
```

Each `s:` line is a certificate the server sent, the `i:` line below it is its issuer. The issuer of the last
certificate in the list is the root you need (servers normally do not send the root itself). Media downloads use
more host names (`*.cdn.whatsapp.net`): check one from the app log (Log > Save to SD) as well.

## 2. Export a root as DER into res/raw

```sh
curl -sO https://curl.se/ca/cacert.pem                      # Mozilla's root list
csplit -s -z -f ca- cacert.pem '/-----BEGIN CERTIFICATE-----/' '{*}'
for f in ca-*; do
  if openssl x509 -in "$f" -noout -subject 2>/dev/null | grep -q "DigiCert Global Root G2"; then
    openssl x509 -in "$f" -outform DER -out res/raw/root_ca_01.crt
  fi
done
rm -f ca-*
```

(On Debian/Ubuntu the same roots are in `/usr/share/ca-certificates/mozilla/`, e.g.
`openssl x509 -in /usr/share/ca-certificates/mozilla/DigiCert_Global_Root_G2.crt -outform DER -out res/raw/root_ca_01.crt`.)

Change the subject text and the output file name for each root. If a server does not send its intermediate
certificate, export the intermediate the same way (from the `-showcerts` output) and add it as another numbered file.

## 3. Check what you exported

```sh
for f in res/raw/root_ca_*.crt; do
  echo "== $f"; openssl x509 -inform DER -in "$f" -noout -subject -enddate -fingerprint -sha256
done
```

Compare the fingerprints with the table above (or with DigiCert's published list).

## 4. Prove the chain validates against exactly your bundle

```sh
for f in res/raw/root_ca_*.crt; do openssl x509 -inform DER -in "$f"; done > /tmp/bundle.pem
for h in web.whatsapp.com mmg.whatsapp.net pps.whatsapp.net; do
  echo "== $h"
  openssl s_client -connect $h:443 -servername $h -CAfile /tmp/bundle.pem -no-CApath \
    -verify_return_error -verify_hostname $h </dev/null 2>&1 | grep -E "Verification|Verify return"
done
```

Every host should report `Verification: OK` / `Verify return code: 0 (ok)`.
