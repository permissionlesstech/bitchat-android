# Cashu token display and mint identity

Cashu tokens are bearer instruments. BitChat decodes them only to render payment
chips and to validate `/pay` input before sending; it never contacts a mint or
custodies funds. Both display decoding and strict send decoding fail closed when
a token's structure or mint identity is ambiguous.

## Duplicate-key and syntax rejection

- V3 (`cashuA`) JSON payloads are validated with strict JSON syntax, a maximum
  nesting depth of 16, and no duplicate object keys (including Unicode escapes
  such as `\u0061mount`) in both display and strict modes.
- V4 (`cashuB`) CBOR maps reject duplicate text keys in both display and strict
  modes.

## Amounts

Amounts in the `sat` unit, or without a unit, use the
[BIP 177](https://github.com/bitcoin/bips/blob/master/bip-0177.mediawiki)
notation: `₿` directly followed by the whole number of base units, grouped with
commas in every locale (`₿10,000` for 10,000 sat). Other units keep the name
given in the token, `msat` and `btc` included. Currency units with minor digits
are shown with their decimals (`9.01 usd`).

## Mint URL identity

Mint URLs are canonicalized before comparing V3 entries or deriving a display
host for V3 and V4 tokens:

- Only `http` and `https` schemes are accepted.
- URLs with userinfo (`user@host`), missing hosts, ports outside `1..65535`, or
  lengths above 512 characters are rejected.
- Scheme and host are lowercased. Default ports (`443` for `https`, `80` for
  `http`) are omitted; non-default ports are preserved.
- A bare root path (`/`) normalizes to the empty path so
  `https://mint.example.com/` and `https://mint.example.com` share one identity.
- All non-root paths, including trailing slashes (`/mint` vs `/mint/`), multiple
  slashes (`//`), queries, and fragments are preserved verbatim.
- The display host is the full lowercased canonical host. Where it does not fit on
  one line, its start is replaced by an ellipsis, never its end: the end says who
  owns the host, and anyone can put a trusted name in front of their own.
  Screen readers get the full host.

## Single-mint V3 rule

All proof-bearing entries in a V3 `token` array must resolve to the same
canonical mint URL, or all omit `mint`. Mixing different mint URLs, mixing
present and omitted `mint` fields, or supplying an invalid non-null `mint` fails
closed (`null` in strict and display decoding), so the payment chip falls back
to its generic label instead of attributing proofs from one mint to another.

## External web redemption

Tapping a payment chip or choosing wallet redemption opens `cashu:<token>`. If
no native `cashu:` wallet handles the intent, the client does not silently open
`redeem.cashu.me`; it prompts for explicit confirmation before launching an
external browser. Choosing web redemption directly also requires explicit
confirmation before launching an external browser, whether Tor routing is
enabled (`TorMode.ON`) or disabled (`TorMode.OFF`), so the bearer token never
leaves the app unconfirmed.

## Contract vectors

`app/src/test/resources/contracts/cashu-mint-identity-v1.csv` contains fixed,
synthetic V3 token vectors independent of production encoders. They pin
root-path normalization, non-root trailing-slash preservation (`/mint` vs
`/mint/`), double-slash root rejection, multi-mint and mixed-mint rejection,
scheme and port separation, userinfo rejection, and duplicate JSON key
rejection across both strict and display decoding.
