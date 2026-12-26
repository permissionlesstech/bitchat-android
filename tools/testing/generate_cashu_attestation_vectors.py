#!/usr/bin/env python3
"""Regenerate synthetic NUT-XX attestation vectors (requires Python cryptography).

All keys and identities are synthetic. Run from any directory; this also
updates a sibling iOS checkout when it exists. Both native suites must pass.
The digest inputs are the ones of the NUT's own test vectors.
"""
from cryptography import x509
from cryptography.x509.oid import NameOID, ObjectIdentifier
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms
from cryptography.hazmat.primitives import hashes, serialization
from datetime import datetime, timedelta, timezone
from pathlib import Path
import hashlib, hmac, base64, json, math
now=datetime(2026,11,27,12,tzinfo=timezone.utc)
b64=lambda v:base64.b64encode(v).decode()
sha=lambda v:hashlib.sha256(v).digest()
def der(tag, data):
    if isinstance(tag,int): tag=bytes([tag])
    size=len(data)
    length=bytes([size]) if size<128 else bytes([128+(size.bit_length()+7)//8])+size.to_bytes((size.bit_length()+7)//8,'big')
    return tag+length+data
seq=lambda *v:der(0x30,b''.join(v))
sett=lambda *v:der(0x31,b''.join(v))
octet=lambda v:der(4,v)
def integer(n,tag=2):
    b=n.to_bytes(max(1,(n.bit_length()+7)//8),'big')
    if b[0]&128:b=b'\0'+b
    return der(tag,b)
def tagged(n,v):
    a=[n&127];n>>=7
    while n:a.insert(0,(n&127)|128);n>>=7
    return der(bytes([0xbf]+a),v)
def cbor(v):
    def head(t,n):
        if n<24:return bytes([t*32+n])
        if n<256:return bytes([t*32+24,n])
        if n<65536:return bytes([t*32+25])+n.to_bytes(2,'big')
        return bytes([t*32+26])+n.to_bytes(4,'big')
    if isinstance(v,int): return head(0,v) if v>=0 else head(1,-1-v)
    if isinstance(v,bytes):return head(2,len(v))+v
    if isinstance(v,str):return head(3,len(v.encode()))+v.encode()
    if isinstance(v,dict):return head(5,len(v))+b''.join(cbor(k)+cbor(x) for k,x in v.items())

# --- secp256k1 and NIP-44 v2, checked against the NIP's own example below ---
def secp_pub(secret):
    return ec.derive_private_key(int.from_bytes(secret,'big'),ec.SECP256K1()).public_key().public_bytes(serialization.Encoding.X962,serialization.PublicFormat.CompressedPoint)
def conversation_key(secret,pub33):
    shared=ec.derive_private_key(int.from_bytes(secret,'big'),ec.SECP256K1()).exchange(ec.ECDH(),ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256K1(),pub33))
    return hmac.new(b'nip44-v2',shared,hashlib.sha256).digest()
def hkdf_expand(prk,info,length):
    out,t,i=b'',b'',1
    while len(out)<length:
        t=hmac.new(prk,t+info+bytes([i]),hashlib.sha256).digest();out+=t;i+=1
    return out[:length]
def padded_len(n):
    if n<=32:return 32
    power=1<<(math.floor(math.log2(n-1))+1)
    chunk=32 if power<=256 else power//8
    return chunk*((n-1)//chunk+1)
def nip44_encrypt(plaintext,ck,nonce):
    keys=hkdf_expand(ck,nonce,76)
    padded=len(plaintext).to_bytes(2,'big')+plaintext+bytes(padded_len(len(plaintext))-len(plaintext))
    ct=Cipher(algorithms.ChaCha20(keys[:32],bytes(4)+keys[32:44]),mode=None).encryptor().update(padded)
    return b64(b'\x02'+nonce+ct+hmac.new(keys[44:],nonce+ct,hashlib.sha256).digest())
one,two=(1).to_bytes(32,'big'),(2).to_bytes(32,'big')
assert conversation_key(one,secp_pub(two)).hex()=='c41c775356fd92eadc63ff5a0dc1da211b268cbea22316767095b2871ea1412d'
assert nip44_encrypt(b'a',conversation_key(one,secp_pub(two)),one).endswith('ee0G5VSK0/9YypIObAtDKfYEAjD35uVkHyB0F4DwrcNaCXlCWZKaArsGrY6M9wnuTMxWfp1RTN9Xga8no+kF5Vsb')

# --- certificates ---
rootkey=ec.derive_private_key(101,ec.SECP256R1());cakey=ec.derive_private_key(102,ec.SECP256R1());key=ec.derive_private_key(103,ec.SECP256R1());evilkey=ec.derive_private_key(104,ec.SECP256R1());otherrootkey=ec.derive_private_key(105,ec.SECP256R1())
serial=1000
def cert(publickey,signkey,subject,issuer,ca=False,extension=None,before=None,after=None):
    global serial;serial+=1
    b=x509.CertificateBuilder().subject_name(x509.Name([x509.NameAttribute(NameOID.COMMON_NAME,subject)])).issuer_name(x509.Name([x509.NameAttribute(NameOID.COMMON_NAME,issuer)])).public_key(publickey).serial_number(serial).not_valid_before(before or now-timedelta(days=365)).not_valid_after(after or now+timedelta(days=365)).add_extension(x509.BasicConstraints(ca=ca,path_length=None),True).add_extension(x509.KeyUsage(digital_signature=True,content_commitment=False,key_encipherment=False,data_encipherment=False,key_agreement=False,key_cert_sign=ca,crl_sign=ca,encipher_only=None,decipher_only=None),True)
    if extension:b=b.add_extension(x509.UnrecognizedExtension(ObjectIdentifier(extension[0]),extension[1]),False)
    return b.sign(signkey,hashes.SHA256()).public_bytes(serialization.Encoding.DER)
spki=lambda k:k.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo)
keyoid='1.3.6.1.4.1.11129.2.1.17';provisioningoid='1.3.6.1.4.1.11129.2.1.30';appleoid='1.2.840.113635.100.8.2'
root=cert(rootkey.public_key(),rootkey,'Synthetic root','Synthetic root',True)
otherroot=cert(otherrootkey.public_key(),otherrootkey,'Synthetic other root','Synthetic other root',True)
# Remotely provisioned attestation key: its certificate carries the provisioning information.
ca=cert(cakey.public_key(),rootkey,'Synthetic issuer','Synthetic root',True,extension=(provisioningoid,cbor({1:16})))
factoryca=cert(cakey.public_key(),rootkey,'Synthetic issuer','Synthetic root',True)
otherca=cert(cakey.public_key(),otherrootkey,'Synthetic issuer','Synthetic other root',True,extension=(provisioningoid,cbor({1:16})))

# --- NUT-XX digests (inputs of the NUT's test vectors) ---
ksecret=one;k=secp_pub(ksecret)
secrets=['407915bc212be61a77e3e6d2aeb4c727980bda51cd06a6afc29e2861768a7837','fe15109314e61d7756b0f8ee0f23a624acaa3f4e042f61433c728c7057b931be']
digest=sha(b'cashu-att-pay-v1'+k+b''.join(sha(s.encode()) for s in secrets))
enroll=sha(b'cashu-att-enroll-v1')
assert (digest.hex(),enroll.hex())==('6aea0b9b1f0521fc86f6bdf7f7a38a7e7bfbaf4686c63db5167d68144a692832','429506b9910b7dfda90478363ce1c3a41630cf7ecc5a0cbadf5b2c18baf06e48')
signer=bytes.fromhex('44'*32);app='TESTTEAM.org.example.wallet';graphene=bytes.fromhex('55'*32)
cases=[]
def evidence(fmt,chain,auth=None,assertion=None):
    # android-rkp is the certificate chain alone; only an App Attest assertion carries a signature.
    e={'f':fmt,'certs':list(map(b64,chain))}
    if auth is not None:e['authData']=b64(auth)
    if assertion is not None:e.update(sigAuthData=b64(assertion),sig=b64(key.sign(sha(assertion+digest),ec.ECDSA(hashes.SHA256()))))
    return e
def android(name,valid,boot=0,locked=True,bootkey=bytes.fromhex('66'*32),attlevel=1,keylevel=1,version=43,patch=202611,daypatch=20261105,package='com.bitchat.droid',signerdigest=signer,expired=False,extended=False,issuer_attestation=False,origin=0,issuer=None,trust=None,development=False,challenge=digest):
    appid=seq(sett(seq(octet(package.encode()),integer(version))),sett(octet(signerdigest)))
    rootoftrust=seq(octet(bootkey),der(1,b'\xff' if locked else b'\0'),integer(boot,10),octet(bytes(32)))
    hw=seq(tagged(702,integer(origin)),tagged(704,rootoftrust),tagged(705,integer(160000)),tagged(706,integer(patch)),tagged(718,integer(daypatch)),tagged(719,integer(daypatch)))
    desc=seq(integer(4),integer(attlevel,10),integer(4),integer(keylevel,10),octet(challenge),octet(b''),seq(tagged(709,octet(appid))),hw)
    leaf=cert(key.public_key(),cakey,'Synthetic app','Synthetic issuer',ca=issuer_attestation,extension=(keyoid,desc),after=now-timedelta(seconds=1) if expired else None)
    chain=[leaf,issuer or ca,trust or root]
    if extended:
        child=cert(evilkey.public_key(),key,'Forged app','Synthetic app',extension=(keyoid,desc))
        chain=[child]+chain
    cases.append({'name':name,'valid':valid,'development':development,'att':evidence('android-rkp',chain)})
android('stock',True)
android('graphene',True,boot=1,bootkey=graphene)
android('unknown_rom',False,boot=1)
android('unlocked',False,locked=False)
android('software_attestation',False,attlevel=0)
android('software_payment_key',False,keylevel=0)
android('imported_payment_key',False,origin=2)
android('unknown_security_level',False,attlevel=3)
android('oversized_security_level',False,attlevel=1 << 64)
android('outdated_app',False,version=42)
android('outdated_patch',False,patch=202501)
android('outdated_vendor',False,daypatch=20250101)
android('future_patch',False,patch=203001)
android('wrong_package',False,package='org.example.other')
android('wrong_signer',False,signerdigest=bytes(32))
android('expired_certificate',False,expired=True)
android('forged_child',False,extended=True)
android('forged_child_of_attested_ca',False,extended=True,issuer_attestation=True)
android('factory_provisioned',False,issuer=factoryca)
android('other_root',False,issuer=otherca,trust=otherroot)
android('other_payment',False,challenge=sha(b'cashu-att-pay-v1'+k+sha(secrets[0].encode())))
android('debug_signer_under_development_policy',True,signerdigest=bytes(32),development=True)
# Layout as iOS emits it: flags 0xc0, and after the fixed part a map with the code-signing validation
# category as four little-endian bytes (2 TestFlight, 3 development, 4 App Store) and the build number as text.
def apple(name,valid,development=False,counter=1,category=4,version='2',stale=False,missing=False,enrollment_counter=0,wrong_app=False,enrollment_flags=0xc0,assertion_flags=0xc0,policy_development=False,integer_category=False):
    public=key.public_key().public_bytes(serialization.Encoding.X962,serialization.PublicFormat.UncompressedPoint)
    rp=sha((app if not wrong_app else 'TESTTEAM.org.example.other').encode())
    cose={1:2,3:-7,-1:1,-2:public[1:33],-3:public[33:]}
    ext=b'' if missing else cbor({'apple_bundle_version_01':version,'apple_validation_category_01':category if integer_category else category.to_bytes(4,'little')})
    auth=rp+bytes([enrollment_flags])+enrollment_counter.to_bytes(4,'big')+(b'appattestdevelop' if development else b'appattest'+bytes(7))+b'\0\x20'+sha(public)+cbor(cose)+ext
    assertion=rp+bytes([assertion_flags])+counter.to_bytes(4,'big')+ext
    enonce=sha(auth+enroll)
    before=now-timedelta(days=8) if stale else now-timedelta(hours=1)
    leaf=cert(key.public_key(),cakey,'Synthetic Apple app','Synthetic issuer',extension=(appleoid,seq(der(0xa1,octet(enonce)))),before=before,after=before+timedelta(minutes=5))
    cases.append({'name':name,'valid':valid,'development':policy_development,'att':evidence('apple-appattest',[leaf,factoryca],auth=auth,assertion=assertion)})
apple('apple_production',True)
apple('apple_testflight',True,category=2)
apple('apple_user_present_flag',True,enrollment_flags=0xc1,assertion_flags=0xc1)
apple('apple_integer_category',False,integer_category=True)
apple('apple_development',False,development=True)
apple('apple_developer_build',False,category=3)
apple('apple_outdated_version',False,version='1')
apple('apple_missing_release_metadata',False,missing=True,enrollment_flags=0x40,assertion_flags=0x00)
apple('apple_zero_assertion_counter',False,counter=0)
apple('apple_nonzero_enrollment_counter',False,enrollment_counter=1)
apple('apple_stale_enrollment',False,stale=True)
apple('apple_wrong_app',False,wrong_app=True)
apple('apple_development_under_development_policy',True,development=True,missing=True,enrollment_flags=0x40,assertion_flags=0x00,wrong_app=True,policy_development=True)

# --- one whole payment: NUT-18 payload with evidence, sealed to k ---
proofs=[{'amount':a,'id':'00synthetic0000','secret':s,'C':secp_pub(two).hex(),'dleq':{'e':'%064x'%3,'s':'%064x'%4,'r':'%064x'%5}} for a,s in zip((8,2),secrets)]
payload=json.dumps({'id':'00'*16,'mint':'https://mint.example','unit':'sat','proofs':proofs,'att':cases[0]['att']},separators=(',',':'))
esecret=two;nonce=bytes.fromhex('11'*32)
envelope={'E':secp_pub(esecret).hex(),'c':nip44_encrypt(payload.encode(),conversation_key(esecret,k),nonce)}
fixture={'now':int(now.timestamp()*1000),'root':b64(root),'rootHash':sha(root).hex(),'rootSpki':sha(spki(rootkey)).hex(),'androidSigner':signer.hex(),'iosAppID':app,'grapheneKey':graphene.hex(),
    'k':k.hex(),'kSecret':ksecret.hex(),'secrets':secrets,'D':digest.hex(),'A':enroll.hex(),
    'envelope':{'e':esecret.hex(),'nonce':nonce.hex(),'plaintext':payload,**envelope},'cases':cases}
repo = Path(__file__).resolve().parents[2]
outputs = [repo / 'app/src/test/resources/contracts/cashu-attestation-v3.json']
ios = repo.parent / 'bitchat' / 'bitchatTests'
if ios.is_dir(): outputs.append(ios / 'CashuFixtures/cashu-attestation-v3.json')
assert len(cases) == 35 and sum(case['valid'] for case in cases) == 7
for file in outputs:
    p=Path(file);p.parent.mkdir(parents=True,exist_ok=True);p.write_text(json.dumps(fixture,indent=2)+'\n')
print('Wrote',len(cases),'synthetic shared verifier cases; envelope',len(envelope['c']),'chars')
