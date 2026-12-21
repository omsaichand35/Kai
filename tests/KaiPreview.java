package companion;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.client.model.HumanoidModel.ArmPose;
import java.awt.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import org.joml.Vector3f;

/** Offline orthographic rendering of the actual baked mesh. No game session required. */
public class KaiPreview {
    static final int W=760,H=540;
    static final BufferedImage out=new BufferedImage(W,H,BufferedImage.TYPE_INT_RGB);
    static final float[] z=new float[W*H];
    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var skin=ImageIO.read(KaiRenderer.class.getResourceAsStream("/assets/companion_nim/textures/entity/kai.png"));
        var root=PlayerModel.createMesh(CubeDeformation.NONE,false).getRoot().bake(64,64);
        var model=new KaiRenderer.Model(root);
        var g=out.createGraphics();
        g.setPaint(new GradientPaint(0,0,new Color(0x152532),0,H,new Color(0x28414a)));
        g.fillRect(0,0,W,H);
        java.util.Arrays.fill(z,Float.POSITIVE_INFINITY);
        for(int i=0;i<2;i++) {
            int cx=190+380*i;
            g.setColor(new Color(0x142631));
            g.fillOval(cx-118,469,236,36);
            var state=new KaiRenderer.State();
            state.showHat=state.showRightSleeve=state.showLeftSleeve=true;
            state.showJacket=state.showLeftPants=state.showRightPants=true;
            state.mainArm=state.attackArm=HumanoidArm.RIGHT;
            state.rightArmPose=state.leftArmPose=ArmPose.EMPTY;
            state.speedValue=1;
            state.walkAnimationSpeed=.22f;
            state.walkAnimationPos=1;
            state.yRot=i==0?12:0;
            model.setupAnim(state);
            var poses=new PoseStack();
            poses.last().pose().rotateX(-.12f).rotateY(i==0?-.43f:2.62f);
            root.visit(poses,(pose,path,index,cube)->{
                for(var face:cube.polygons) {
                    var normal=pose.pose().transformDirection(new Vector3f(face.normal()));
                    if(normal.z()>=0)continue;
                    float light=.74f-.2f*normal.y()-.2f*normal.z()-.10f*normal.x();
                    var v=face.vertices();
                    Vector3f[] p=new Vector3f[4];
                    for(int j=0;j<4;j++) {
                        var a=v[j];
                        p[j]=pose.pose().transformPosition(new Vector3f(a.worldX(),a.worldY(),a.worldZ())).mul(216).add(cx,165,0);
                    }
                    var a=p[0]; var b=p[1].sub(a); var c=p[3].sub(a);
                    float det=b.x*c.y-b.y*c.x;
                    if(Math.abs(det)<.01)continue;
                    for(int y=0;y<H;y++)for(int x=Math.max(0,cx-185);x<cx+185;x++){
                        float r=((x-a.x)*c.y-(y-a.y)*c.x)/det;
                        float s=((y-a.y)*b.x-(x-a.x)*b.y)/det;
                        if(r<0||s<0||r>=1||s>=1)continue;
                        float d=a.z+r*b.z+s*c.z;
                        if(d>=z[y*W+x])continue;
                        int u=(int)(64*(v[0].u()+r*(v[1].u()-v[0].u())+s*(v[3].u()-v[0].u())));
                        int t=(int)(64*(v[0].v()+r*(v[1].v()-v[0].v())+s*(v[3].v()-v[0].v())));
                        int rgb=skin.getRGB(Math.clamp(u,0,63),Math.clamp(t,0,63));
                        if((rgb>>>24)==0)continue;
                        z[y*W+x]=d;
                        int color=0;
                        for(int k=0;k<24;k+=8)color|=Math.min(255,(int)(((rgb>>k)&255)*light))<<k;
                        out.setRGB(x,y,color);
                    }
                }
            });
        }
        g.dispose();
        ImageIO.write(out,"png",new java.io.File(args[0]));
    }
}
