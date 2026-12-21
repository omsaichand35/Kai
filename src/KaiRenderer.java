package companion;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.HumanoidModel.ArmPose;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;

/** The server still owns the same companion. Only this renderer uses the player skeleton. */
public final class KaiRenderer extends HumanoidMobRenderer<Villager,AvatarRenderState,PlayerModel> {
    static final Identifier SKIN=Identifier.fromNamespaceAndPath("companion_nim","textures/entity/kai.png");
    public static final class State extends AvatarRenderState {
        boolean eating;
    }
    private final ItemModelResolver items;

    static final class Model extends PlayerModel {
        Model(net.minecraft.client.model.geom.ModelPart root) {super(root,false);}
        @Override public void setupAnim(AvatarRenderState avatar) {
            super.setupAnim(avatar);
            if(avatar instanceof State s && s.eating) {
                boolean right=s.mainArm==HumanoidArm.RIGHT;
                var arm=right?rightArm:leftArm;
                arm.xRot=-1.35f+head.xRot*.5f+.12f*(float)Math.sin(s.ageInTicks*1.3f);
                arm.yRot=right?-.48f:.48f;
            }
        }
    }

    public KaiRenderer(EntityRendererProvider.Context context) {
        super(context,new Model(context.bakeLayer(ModelLayers.PLAYER)),.5f);
        items=context.getItemModelResolver();
        ArmorModelSet<HumanoidModel<AvatarRenderState>> armor=ArmorModelSet.bake(
            ModelLayers.PLAYER_ARMOR,context.getModelSet(),HumanoidModel::new);
        addLayer(new HumanoidArmorLayer<>(this,armor,context.getEquipmentRenderer()));
    }

    @Override public State createRenderState(){return new State();}
    @Override public Identifier getTextureLocation(AvatarRenderState state){return SKIN;}

    static ArmPose pose(ItemStack stack,boolean main,boolean blocking) {
        if(stack.isEmpty()) return ArmPose.EMPTY;
        if(main && stack.is(Items.BOW)) return ArmPose.BOW_AND_ARROW;
        if(!main && blocking && stack.is(Items.SHIELD)) return ArmPose.BLOCK;
        return ArmPose.ITEM;
    }

    @Override protected ArmPose getArmPose(Villager kai,HumanoidArm arm) {
        boolean main=arm==kai.getMainArm();
        return pose(main?kai.getMainHandItem():kai.getOffhandItem(),main,HandVisual.blocking(kai));
    }

    @Override public void extractRenderState(Villager kai,AvatarRenderState avatar,float partial) {
        super.extractRenderState(kai,avatar,partial);
        var state=(State)avatar;
        state.id=kai.getId();
        state.showHat=state.showJacket=state.showLeftPants=state.showRightPants=true;
        state.showLeftSleeve=state.showRightSleeve=true;
        state.eating=kai.getMainHandItem().has(DataComponents.FOOD);
        Item shown=HandVisual.shown(kai);
        if(shown==null || !kai.getMainHandItem().isEmpty() || kai.isSleeping()) return;
        var stack=new ItemStack(shown);
        boolean right=state.mainArm==HumanoidArm.RIGHT;
        if(right) {
            state.rightHandItemStack=stack;
            state.rightArmPose=ArmPose.ITEM;
        } else {
            state.leftHandItemStack=stack;
            state.leftArmPose=ArmPose.ITEM;
        }
        items.updateForLiving(state.getMainHandItemState(),stack,
            right?ItemDisplayContext.THIRD_PERSON_RIGHT_HAND:ItemDisplayContext.THIRD_PERSON_LEFT_HAND,kai);
    }
}
