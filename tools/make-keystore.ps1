# Only for forks with a different app ID. Android updates require the original private key.
param([Parameter(Mandatory)][string]$ForkKeystore)
$ErrorActionPreference = 'Stop'
if (Test-Path -LiteralPath $ForkKeystore) { throw 'Keystore already exists.' }
# Let keytool prompt at the console. Never put a password in this file or on its command line.
& keytool -genkeypair -keystore $ForkKeystore -alias termfold -storetype PKCS12 -keyalg RSA -keysize 4096 -validity 20000
if ($LASTEXITCODE) { throw 'Could not create keystore.' }
