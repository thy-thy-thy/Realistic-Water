package me.skaffy.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import me.skaffy.block.RealisticBanner;
import me.skaffy.client.cloth.ClothGrid;
import me.skaffy.client.cloth.ClothManager;
import me.skaffy.client.cloth.ClothMeshRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.object.banner.BannerModel;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import net.minecraft.client.renderer.blockentity.state.BannerRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.client.resources.model.sprite.SpriteId;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.Unit;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BannerRenderer.class)
public abstract class BannerRendererMixin {
	/** Model parts are authored in 1/16 block units; BannerRenderState.transformation maps those units to block space. */
	private static final float PIXEL = 1.0F / 16.0F;
	/** BannerFlagModel's flag cube is 20 px wide, so its top edge is +/- 10 px from the part origin. */
	private static final float FLAG_HALF_WIDTH = 10.0F * PIXEL;
	/** Middle of the flag's 1 px thickness (the cube spans -2 px .. -1 px on the part's local Z axis). */
	private static final float FLAG_Z_INSET = -1.5F * PIXEL;

	// Pole + crossbar models, baked lazily for the current EntityModelSet (it is replaced on resource reload).
	private static EntityModelSet bakedFor;
	private static BannerModel standingPole;
	private static BannerModel wallPoleBar;

	@Inject(
		method = "submit(Lnet/minecraft/client/renderer/blockentity/state/BannerRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
		at = @At("HEAD"),
		cancellable = true
	)
	private void realisticWater$submitClothBanner(
		BannerRenderState state,
		PoseStack poseStack,
		SubmitNodeCollector collector,
		CameraRenderState cameraState,
		CallbackInfo ci
	) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null || state.transformation == null) {
			return;
		}

		BlockPos pos = state.blockPos;
		// Only the mod's own "Realistic Banner" gets the simulated cloth; vanilla banners render unchanged.
		if (!(level.getBlockState(pos).getBlock() instanceof RealisticBanner)) {
			return;
		}

		boolean ground = state.attachmentType == BannerBlock.AttachmentType.GROUND;

		// Flag part origin in model space (BannerFlagModel.createFlagLayer). Standing banners hang the flag
		// from 44 px above the block origin, wall banners from 20.5 px and 10.5 px out from the wall.
		float flagTopY = (ground ? -44.0F : -20.5F) * PIXEL;
		float flagCenterZ = (ground ? 0.0F : 10.5F) * PIXEL + FLAG_Z_INSET;

		Matrix4fc mat = state.transformation.getMatrix();
		Vector3f pL = mat.transformPosition(-FLAG_HALF_WIDTH, flagTopY, flagCenterZ, new Vector3f());
		Vector3f pR = mat.transformPosition(FLAG_HALF_WIDTH, flagTopY, flagCenterZ, new Vector3f());
		Vector3f centre = mat.transformPosition(0.0F, flagTopY, flagCenterZ, new Vector3f());

		Vec3 topLeft = new Vec3(pos.getX() + pL.x, pos.getY() + pL.y, pos.getZ() + pL.z);
		Vec3 topRight = new Vec3(pos.getX() + pR.x, pos.getY() + pR.y, pos.getZ() + pR.z);

		// The pole sits at the middle of the block, so the flag direction is "block centre -> flag centre".
		float outX = centre.x - 0.5F;
		float outZ = centre.z - 0.5F;
		Vec3 outward = outX * outX + outZ * outZ > 1.0E-6F ? new Vec3(outX, 0.0, outZ).normalize() : new Vec3(0.0, 0.0, 1.0);

		ClothGrid grid = ClothManager.banner(level, pos, topLeft, topRight, outward);
		int light = state.lightCoords;
		DyeColor baseColor = state.baseColor;
		BannerPatternLayers patterns = state.patterns;
		SpriteGetter sprites = Minecraft.getInstance().getAtlasManager();

		// Vanilla renders the flag from a separate model; keep its pole and crossbar so only the cloth is custom.
		poseStack.pushPose();
		poseStack.mulPose(state.transformation);
		collector.submitModel(
			ground ? standingPole() : wallPoleBar(), Unit.INSTANCE, poseStack,
			light, OverlayTexture.NO_OVERLAY, -1, Sheets.BANNER_BASE, sprites, 0
		);
		poseStack.popPose();

		collector.submitCustomGeometry(poseStack, RenderTypes.entitySolid(Sheets.BANNER_SHEET), (pose, consumer) -> {
			PoseStack localStack = new PoseStack();
			localStack.last().pose().set(pose.pose());
			localStack.last().normal().set(pose.normal());

			ClothMeshRenderer.renderSprite(
				localStack, consumer, grid,
				pos.getX(), pos.getY(), pos.getZ(),
				sprites.get(Sheets.BANNER_BASE), light, ARGB.opaque(baseColor.getTextureDiffuseColor())
			);

			for (BannerPatternLayers.Layer layer : patterns.layers()) {
				SpriteId patternId = Sheets.getBannerSprite(layer.pattern());
				ClothMeshRenderer.renderSprite(
					localStack, consumer, grid,
					pos.getX(), pos.getY(), pos.getZ(),
					sprites.get(patternId), light, ARGB.opaque(layer.color().getTextureDiffuseColor())
				);
			}
		});

		ci.cancel();
	}

	private static BannerModel standingPole() {
		refreshModels();
		return standingPole;
	}

	private static BannerModel wallPoleBar() {
		refreshModels();
		return wallPoleBar;
	}

	private static void refreshModels() {
		EntityModelSet models = Minecraft.getInstance().getEntityModels();
		if (models != bakedFor) {
			bakedFor = models;
			standingPole = new BannerModel(models.bakeLayer(ModelLayers.STANDING_BANNER));
			wallPoleBar = new BannerModel(models.bakeLayer(ModelLayers.WALL_BANNER));
		}
	}
}
