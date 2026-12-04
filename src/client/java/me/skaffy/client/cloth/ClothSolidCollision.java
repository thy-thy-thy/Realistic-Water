package me.skaffy.client.cloth;

/**
 * Solid-block push-out for cloth vertices.
 *
 * <p>Cloth is drawn as a zero-thickness double-sided mesh, so a vertex is treated as if it carried
 * {@link #THICKNESS_PADDING} of fabric on each side: it is pushed out of a solid box as soon as it comes
 * closer than that to the box surface, which keeps the drawn fabric visibly in front of a wall face
 * instead of z-fighting with it or sinking into the block.</p>
 *
 * <p>{@link #pushSegment} covers the space <em>between</em> vertices. The renderer interpolates quad edges
 * linearly, so a wall corner poking between two vertices would still show through; probing an edge at
 * quarter, half and three-quarter length pushes the endpoints apart until the whole run clears the block.
 * {@link #pushQuad} does the same for a quad's interior, which catches a block corner buried inside a quad
 * whose edges happen to pass around it.</p>
 *
 * <p>Pushing out of one block can land the vertex inside the block next to it, so a probe weighs the faces of
 * every box it overlaps and prefers the cheapest push that lands free; only when nothing escapes does it
 * fall back to the shallowest push, which still moves the vertex towards the surface.</p>
 *
 * <p>Minecraft-free on purpose: the caller supplies the nearby solid boxes ({@link Boxes}), so the push-out
 * can be exercised against synthetic geometry without a client world. Callers pass one reusable
 * {@link Contact} per step; a step probes every vertex and edge, so it must not allocate.</p>
 */
public final class ClothSolidCollision {
	/** Half thickness of the fabric, in blocks: how close a vertex may get to a solid surface. */
	public static final float THICKNESS_PADDING = 0.02F;
	/** Extra clearance added after a push-out so the next pass does not re-detect the same contact. */
	private static final float CLEARANCE = 0.002F;
	/** Fraction of the tangential velocity kept after a push-out, so fabric slides down a wall instead of sticking. */
	private static final float SLIDE_RETAINED = 0.85F;
	/** Where along an edge the cloth is probed between its two vertices. */
	private static final float[] EDGE_SAMPLES = {0.25F, 0.5F, 0.75F};
	/** Largest displacement a probe may hand to a single vertex, so a pinned anchor cannot drag the grid. */
	private static final float MAX_VERTEX_PUSH = 0.15F;

	/** The solid AABBs near the cloth, in world coordinates. */
	public interface Boxes {
		int count();

		/**
		 * The boxes packed as six doubles each: minX, minY, minZ, maxX, maxY, maxZ. A step probes every
		 * vertex and edge of the grid against the same boxes, so the probe reads this array instead of
		 * calling six accessors per box; the array may be longer than {@code count() * 6}.
		 */
		double[] packed();
	}

	/** The direction a probe has to travel to leave the solid boxes it overlaps. */
	public static final class Contact {
		double nx;
		double ny;
		double nz;
	}

	private ClothSolidCollision() {
	}

	/**
	 * Pushes every movable vertex out of the solid boxes. A vertex pushed into a face loses the velocity
	 * heading into it and keeps the rest, so the fabric slides along the wall rather than bouncing off.
	 */
	public static void pushVertices(float[] x, float[] y, float[] z, float[] px, float[] py, float[] pz,
		boolean[] immovable, Boxes boxes, float pad, Contact scratch) {
		int count = boxes.count();
		if (count == 0) {
			return;
		}
		double[] solids = boxes.packed();
		for (int i = 0; i < x.length; i++) {
			if (immovable[i]) {
				continue;
			}
			float push = escape(x[i], y[i], z[i], solids, count, pad, scratch);
			if (push <= 0.0F) {
				continue;
			}
			move(i, push, scratch, x, y, z, px, py, pz);
		}
	}

	/**
	 * Probes a cloth edge between its two vertices and shares the push-out between them, weighted so an
	 * immovable vertex (a pinned anchor) never moves.
	 */
	public static void pushSegment(int a, int b, float[] x, float[] y, float[] z, float[] px, float[] py, float[] pz,
		boolean[] immovable, Boxes boxes, float pad, Contact scratch) {
		int count = boxes.count();
		if (count == 0 || (immovable[a] && immovable[b])) {
			return;
		}
		double[] solids = boxes.packed();
		for (float t : EDGE_SAMPLES) {
			float push = escape(x[a] + (x[b] - x[a]) * t, y[a] + (y[b] - y[a]) * t, z[a] + (z[b] - z[a]) * t,
				solids, count, pad, scratch);
			if (push <= 0.0F) {
				continue;
			}
			// Moving a vertex by d shifts the probe point by d * (1 - t) for the start and d * t for the end,
			// so the shares have to solve (1 - t) * da + t * db = push. Splitting them in proportion to each
			// vertex's lever arm keeps both endpoints equally loaded when neither is pinned.
			float leverA = immovable[a] ? 0.0F : 1.0F - t;
			float leverB = immovable[b] ? 0.0F : t;
			float weight = leverA * leverA + leverB * leverB;
			if (weight <= 1.0e-4F) {
				continue;
			}
			shareVertex(a, push * leverA / weight, scratch, x, y, z, px, py, pz);
			shareVertex(b, push * leverB / weight, scratch, x, y, z, px, py, pz);
		}
	}

	/** Probes the middle of a quad and shares the push-out between its four vertices. */
	public static void pushQuad(int a, int b, int c, int d, float[] x, float[] y, float[] z, float[] px, float[] py,
		float[] pz, boolean[] immovable, Boxes boxes, float pad, Contact scratch) {
		int count = boxes.count();
		if (count == 0) {
			return;
		}
		double[] solids = boxes.packed();
		float push = escape(
			(x[a] + x[b] + x[c] + x[d]) * 0.25F,
			(y[a] + y[b] + y[c] + y[d]) * 0.25F,
			(z[a] + z[b] + z[c] + z[d]) * 0.25F,
			solids, count, pad, scratch);
		if (push <= 0.0F) {
			return;
		}
		int movable = (immovable[a] ? 0 : 1) + (immovable[b] ? 0 : 1) + (immovable[c] ? 0 : 1) + (immovable[d] ? 0 : 1);
		if (movable == 0) {
			return;
		}
		// The centre is the mean of the four corners, so each corner moves 4 * push / movable to shift it by push.
		float share = push * 4.0F / movable;
		if (!immovable[a]) {
			shareVertex(a, share, scratch, x, y, z, px, py, pz);
		}
		if (!immovable[b]) {
			shareVertex(b, share, scratch, x, y, z, px, py, pz);
		}
		if (!immovable[c]) {
			shareVertex(c, share, scratch, x, y, z, px, py, pz);
		}
		if (!immovable[d]) {
			shareVertex(d, share, scratch, x, y, z, px, py, pz);
		}
	}

	/**
	 * Distance and outward direction needed to move a padded point clear of the solid boxes it overlaps,
	 * written to {@code contact}. Returns 0 when the point is already free.
	 */
	private static float escape(double cx, double cy, double cz, double[] solids, int count, float pad, Contact contact) {
		contact.nx = 0.0;
		contact.ny = 0.0;
		contact.nz = 0.0;

		float cheapest = 0.0F;
		double cheapestX = 0.0, cheapestY = 0.0, cheapestZ = 0.0;
		int hitCount = 0;

		for (int i = 0, o = 0; i < count; i++, o += 6) {
			if (!overlaps(cx, cy, cz, solids, o, pad)) {
				continue;
			}
			hitCount++;
			int face = shallowestFace(cx, cy, cz, solids, o, pad);
			float dist = faceDistance(cx, cy, cz, solids, o, pad, face);
			if (cheapest <= 0.0F || dist < cheapest) {
				cheapest = dist;
				cheapestX = faceX(face);
				cheapestY = faceY(face);
				cheapestZ = faceZ(face);
			}
		}

		if (hitCount == 0) {
			return 0.0F;
		}

		float push = cheapest + CLEARANCE;
		contact.nx = cheapestX;
		contact.ny = cheapestY;
		contact.nz = cheapestZ;
		if (clears(cx + cheapestX * push, cy + cheapestY * push, cz + cheapestZ * push, solids, count, pad)) {
			return push;
		}

		// The shallowest face lands inside a neighbouring block (a wall corner, or two touching blocks),
		// so look for any face that escapes and take the cheapest of those.
		float best = 0.0F;
		double bestX = cheapestX, bestY = cheapestY, bestZ = cheapestZ;
		for (int i = 0, o = 0; i < count; i++, o += 6) {
			if (!overlaps(cx, cy, cz, solids, o, pad)) {
				continue;
			}
			for (int face = 0; face < 6; face++) {
				float dist = faceDistance(cx, cy, cz, solids, o, pad, face) + CLEARANCE;
				if (best > 0.0F && dist >= best) {
					continue;
				}
				double nx = faceX(face);
				double ny = faceY(face);
				double nz = faceZ(face);
				if (clears(cx + nx * dist, cy + ny * dist, cz + nz * dist, solids, count, pad)) {
					best = dist;
					bestX = nx;
					bestY = ny;
					bestZ = nz;
				}
			}
		}

		contact.nx = bestX;
		contact.ny = bestY;
		contact.nz = bestZ;
		return best > 0.0F ? best : push;
	}

	/** True when the padded point is inside the box at {@code offset}. */
	private static boolean overlaps(double cx, double cy, double cz, double[] solids, int offset, float pad) {
		return cx >= solids[offset] - pad && cx <= solids[offset + 3] + pad
			&& cy >= solids[offset + 1] - pad && cy <= solids[offset + 4] + pad
			&& cz >= solids[offset + 2] - pad && cz <= solids[offset + 5] + pad;
	}

	/** True when the padded point is outside every solid box. */
	private static boolean clears(double cx, double cy, double cz, double[] solids, int count, float pad) {
		for (int i = 0, o = 0; i < count; i++, o += 6) {
			if (overlaps(cx, cy, cz, solids, o, pad)) {
				return false;
			}
		}
		return true;
	}

	/** Index of the face of the box at {@code offset} nearest to the point: 0 = -x, 1 = +x, 2 = -y, 3 = +y, 4 = -z, 5 = +z. */
	private static int shallowestFace(double cx, double cy, double cz, double[] solids, int offset, float pad) {
		float best = faceDistance(cx, cy, cz, solids, offset, pad, 0);
		int face = 0;
		for (int f = 1; f < 6; f++) {
			float dist = faceDistance(cx, cy, cz, solids, offset, pad, f);
			if (dist < best) {
				best = dist;
				face = f;
			}
		}
		return face;
	}

	/**
	 * Distance from the padded point to face {@code face} of the box at {@code offset}, i.e. how far it
	 * must travel to leave that face.
	 */
	private static float faceDistance(double cx, double cy, double cz, double[] solids, int offset, float pad, int face) {
		return switch (face) {
			case 0 -> (float) (cx - (solids[offset] - pad));
			case 1 -> (float) ((solids[offset + 3] + pad) - cx);
			case 2 -> (float) (cy - (solids[offset + 1] - pad));
			case 3 -> (float) ((solids[offset + 4] + pad) - cy);
			case 4 -> (float) (cz - (solids[offset + 2] - pad));
			default -> (float) ((solids[offset + 5] + pad) - cz);
		};
	}

	/** Outward unit direction of face {@code face}. */
	private static double faceX(int face) {
		return face == 0 ? -1.0 : face == 1 ? 1.0 : 0.0;
	}

	private static double faceY(int face) {
		return face == 2 ? -1.0 : face == 3 ? 1.0 : 0.0;
	}

	private static double faceZ(int face) {
		return face == 4 ? -1.0 : face == 5 ? 1.0 : 0.0;
	}

	/** Moves a vertex and rewrites its previous position so only the tangential velocity survives. */
	private static void move(int i, float amount, Contact contact, float[] x, float[] y, float[] z, float[] px,
		float[] py, float[] pz) {
		// The velocity is read before the push, otherwise the push-out itself would become momentum away
		// from the wall and the fabric would pop off the surface it is resting on.
		float vx = x[i] - px[i];
		float vy = y[i] - py[i];
		float vz = z[i] - pz[i];

		x[i] += (float) contact.nx * amount;
		y[i] += (float) contact.ny * amount;
		z[i] += (float) contact.nz * amount;

		float into = vx * (float) contact.nx + vy * (float) contact.ny + vz * (float) contact.nz;
		if (into < 0.0F) {
			vx -= (float) contact.nx * into;
			vy -= (float) contact.ny * into;
			vz -= (float) contact.nz * into;
		}
		px[i] = x[i] - vx * SLIDE_RETAINED;
		py[i] = y[i] - vy * SLIDE_RETAINED;
		pz[i] = z[i] - vz * SLIDE_RETAINED;
	}

	/** Applies a share of a probe push-out to one vertex, capped so a pinned anchor cannot drag the grid. */
	private static void shareVertex(int i, float amount, Contact contact, float[] x, float[] y, float[] z, float[] px,
		float[] py, float[] pz) {
		move(i, Math.min(amount, MAX_VERTEX_PUSH), contact, x, y, z, px, py, pz);
	}
}
