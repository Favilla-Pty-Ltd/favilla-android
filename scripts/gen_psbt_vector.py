import json, struct
from embit import bip39, bip32, script
from embit.networks import NETWORKS
from embit.transaction import Transaction, TransactionInput, TransactionOutput
from embit.psbt import PSBT, DerivationPath
from embit.finalizer import finalize_psbt

net = NETWORKS["main"]
seed = bip39.mnemonic_to_seed("abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about")
root = bip32.HDKey.from_seed(seed, version=net["xprv"])
fp = root.my_fingerprint
acct = root.derive("m/84h/0h/0h")
# input key at 0/0, change at 1/0
k_in = acct.derive([0,0])
k_chg = acct.derive([1,0])
spk_in = script.p2wpkh(k_in.key)        # P2WPKH scriptPubKey for the input
spk_chg = script.p2wpkh(k_chg.key)

# A funding tx paying 100000 sat to spk_in (vout 0)
fund = Transaction(version=2, vin=[TransactionInput(bytes(32), 0xffffffff, script.Script(b""))],
                   vout=[TransactionOutput(100000, spk_in)])
fund_txid = bytes.fromhex(fund.txid().hex())

# Spend: input = fund:0, outputs = 90000 to an external p2wpkh + 9000 change (fee 1000)
ext = script.p2wpkh(root.derive("m/84h/0h/0h").derive([0,5]).key)
tx = Transaction(version=2,
    vin=[TransactionInput(fund.txid(), 0, sequence=0xfffffffd)],
    vout=[TransactionOutput(90000, ext), TransactionOutput(9000, spk_chg)])
p = PSBT(tx)
p.inputs[0].witness_utxo = TransactionOutput(100000, spk_in)
p.inputs[0].non_witness_utxo = fund
p.inputs[0].bip32_derivations[k_in.to_public().key] = DerivationPath(fp, [bip32.HARDENED_INDEX+84, bip32.HARDENED_INDEX+0, bip32.HARDENED_INDEX+0, 0, 0])
unsigned = p.to_string()

ps = PSBT.from_string(unsigned)
n = ps.sign_with(root)
assert n == 1, f"signed {n}"
signed = ps.to_string()
final = finalize_psbt(ps)
out = {
  "account_xpub": acct.to_public().to_string(),
  "unsigned": unsigned,
  "signed": signed,
  "final_tx": final.serialize().hex(),
  "txid": final.txid().hex(),
  "in_pub": k_in.key.sec().hex(),
}
open("psbt_vector.json","w").write(json.dumps(out, indent=1))
print("txid", out["txid"])
print("final len", len(out["final_tx"])//2, "bytes")
print("account xpub", out["account_xpub"][:20], "...")
