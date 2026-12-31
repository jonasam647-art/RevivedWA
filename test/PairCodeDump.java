import com.revivedwa.wa.PairCode;
import com.revivedwa.crypto.*;
public class PairCodeDump {
  static byte[] seq(int n,int s){byte[] b=new byte[n];for(int i=0;i<n;i++)b[i]=(byte)(s+i*7);return b;}
  public static void main(String[] a){
    String code=PairCode.encode(seq(5,3)); System.out.println("code "+code);
    byte[] ephPriv=Curve25519.clamp(seq(32,11)); byte[] ephPub=Curve25519.publicKey(ephPriv);
    long t=System.currentTimeMillis();
    byte[] wrapped=PairCode.wrapEphemeral(code,seq(32,40),seq(16,90),ephPub);
    System.out.println("pbkdf2ms "+(System.currentTimeMillis()-t));
    System.out.println("wrapped "+Hash.hex(wrapped));
    byte[] pPriv=Curve25519.clamp(seq(32,21)); byte[] pPub=Curve25519.publicKey(pPriv);
    byte[] pw=PairCode.wrapEphemeral(code,seq(32,50),seq(16,70),pPub);
    System.out.println("unwrap_ok "+Hash.equal(PairCode.unwrapPrimary(code,pw),pPub));
    byte[] idPriv=Curve25519.clamp(seq(32,31)); byte[] idPub=Curve25519.publicKey(idPriv);
    byte[] pidPriv=Curve25519.clamp(seq(32,41)); byte[] pidPub=Curve25519.publicKey(pidPriv);
    PairCode.Finish f=PairCode.finish(ephPriv,pPub,idPriv,idPub,pidPub,seq(32,100),seq(32,110),seq(12,120));
    System.out.println("bundle "+Hash.hex(f.wrappedKeyBundle));
    System.out.println("adv "+Hash.hex(f.advSecret));
    System.out.println("ephpub "+Hash.hex(ephPub)+" ppub "+Hash.hex(pPub)+" idpub "+Hash.hex(idPub)+" pidpub "+Hash.hex(pidPub));
  }
}
