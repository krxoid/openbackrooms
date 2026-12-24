#include "OpenBackroomsWorld.h"

#include "Components/RectLightComponent.h"
#include "Components/SceneComponent.h"
#include "Engine/World.h"
#include "GameFramework/Pawn.h"
#include "GameFramework/PlayerController.h"
#include "Materials/MaterialInterface.h"
#include "ProceduralMeshComponent.h"

#include <cmath>

namespace
{
	// Deterministic layout constants. Coordinates below are Java metres unless a
	// name ends in Cell (2 m grid) or Tile (0.5 m ceiling tile).
	constexpr uint64 WorldSeed = 12345ULL;
	constexpr int32 CellsPerChunk = 8;
	constexpr int32 TilesPerChunk = 32;
	constexpr int32 MacroCells = 4; // 8 m room block (2 x 2 blocks per chunk)
	constexpr int32 LightTilesPerChunk = 64; // 8 x 8 panels per 16 m chunk
	constexpr double CellSizeMeters = 2.0;
	constexpr double ChunkSizeMeters = 16.0;
	constexpr double CeilingTileSizeMeters = 0.5;
	constexpr int32 LightTileInterval = 4;
	constexpr float LightPanelSizeMeters = 0.42f;
	constexpr float WallHeightMeters = 3.2f;
	constexpr float DoorHeightMeters = 2.2f;
	constexpr float DoorWidthMeters = 1.0f;
	constexpr float PillarSizeMeters = 0.46f;
	// Keep impossible-wall features away from the fixed pawn spawn cell.
	constexpr double SpawnJavaX = 1.0;
	constexpr double SpawnJavaZ = 5.0;
	constexpr float LightPanelDropMeters = 0.005f;
	constexpr float AreaLightDropMeters = 0.055f;
	constexpr float TextureScale = 0.5f;

	// Minecraft-style chunk streaming around the player. The light pool is only
	// large enough for the 3 x 3 chunks whose emitters can reach the player.
	constexpr int32 ChunkLoadingRadius = 2; // 5 x 5 chunks = 80 m loaded
	constexpr int32 ChunkUnloadRadius = 3;  // hysteresis avoids edge thrashing
	constexpr int32 ActiveLightChunkRadius = 1; // 3 x 3 chunks = 576 lights
	constexpr int32 ChunksBuiltPerTick = 2;

	// World material sections, matching texture layers in the Java renderer.
	enum ESection : int32
	{
		Sec_Wallpaper = 0,
		Sec_Carpet = 1,
		Sec_Ceiling = 2,
		Sec_LightPanel = 3,
		Sec_Count = 4
	};

	enum class EEdgeType : uint8
	{
		Open,
		Wall,
		Door
	};

	enum class EArchetype : uint8
	{
		HallPillars = 0,
		RoomsFour,
		RoomsTwo,
		Corridor,
		HallColumn,
		OffsetRooms,
		Count
	};

	// Java area-light radiance (22, 20, 16) used as nits for the rect lights.
	constexpr float LightRadianceR = 22.0f;
	constexpr float LightRadianceG = 20.0f;
	constexpr float LightRadianceB = 16.0f;
	constexpr float LightAttenuationRadiusCm = 800.0f;

	TAutoConsoleVariable<int32> CVarBackroomsShadows(
		TEXT("r.Backrooms.Shadows"),
		1,
		TEXT("Backrooms light shadows: 0=off, 1=nearest lights, 2=all active panel lights."),
		ECVF_Cheat);

	TAutoConsoleVariable<int32> CVarBackroomsShadowLightCount(
		TEXT("r.Backrooms.ShadowLightCount"),
		8,
		TEXT("How many nearest panel lights cast dynamic shadows when r.Backrooms.Shadows=1."),
		ECVF_Cheat);

	TAutoConsoleVariable<float> CVarBackroomsLightScale(
		TEXT("r.Backrooms.LightScale"),
		1.0f,
		TEXT("Scale factor applied to panel rect-light radiance."),
		ECVF_Cheat);

	TAutoConsoleVariable<float> CVarBackroomsLightRadius(
		TEXT("r.Backrooms.LightRadius"),
		LightAttenuationRadiusCm,
		TEXT("Attenuation radius in cm for panel rect lights."),
		ECVF_Cheat);

	FORCEINLINE uint64 RotateLeft64(uint64 Value, int32 Amount)
	{
		return (Value << Amount) | (Value >> (64 - Amount));
	}

	FORCEINLINE uint64 HashCells(uint64 Seed, uint64 A, uint64 B, uint64 C)
	{
		uint64 Hash = Seed;
		Hash ^= A + 0x9E3779B97F4A7C15ULL + (Hash << 6) + (Hash >> 2);
		Hash = RotateLeft64(Hash, 27);
		Hash ^= B + 0xC2B2AE3D27D4EB4FULL + (Hash << 6) + (Hash >> 2);
		Hash = RotateLeft64(Hash, 31);
		Hash ^= C + 0x165667B19E3779F9ULL + (Hash << 6) + (Hash >> 2);
		Hash = (Hash ^ (Hash >> 30)) * 0xBF58476D1CE4E5B9ULL;
		Hash = (Hash ^ (Hash >> 27)) * 0x94D049BB133111EBULL;
		return Hash ^ (Hash >> 31);
	}

	FORCEINLINE double HashUnit(uint64 Hash)
	{
		return static_cast<double>(Hash >> 11) * 0x1.0p-53;
	}

	FORCEINLINE int32 HashMod(uint64 Hash, int32 Count)
	{
		return static_cast<int32>(Hash % static_cast<uint64>(Count));
	}

	FORCEINLINE uint64 CoordKey(int64 Value)
	{
		return static_cast<uint64>(Value);
	}

	FORCEINLINE int64 FloorDiv(int64 Value, int64 Divisor)
	{
		if (Value >= 0)
		{
			return Value / Divisor;
		}
		return -((-Value + Divisor - 1) / Divisor);
	}

	FORCEINLINE int64 FloorMod(int64 Value, int64 Divisor)
	{
		const int64 Result = Value % Divisor;
		return Result < 0 ? Result + Divisor : Result;
	}

	FORCEINLINE FVector ToUE(double X, double Y, double Z)
	{
		// Java (X, Y, Z) metres -> Unreal (X, Y, Z) centimetres.
		return FVector(X * 100.0, Z * 100.0, Y * 100.0);
	}

	FORCEINLINE FVector ToUEDir(double X, double Y, double Z)
	{
		return FVector(X, Z, Y);
	}

	EArchetype BackroomsArchetype(uint64 Seed, int64 MacroX, int64 MacroZ)
	{
		const uint64 Hash = HashCells(Seed, 101ULL, CoordKey(MacroX), CoordKey(MacroZ));
		return static_cast<EArchetype>(HashMod(Hash, static_cast<int32>(EArchetype::Count)));
	}

	/** Background edge of a macro room block with a coherent run of openings. */
	EEdgeType BoundaryEdge(
		uint64 Seed,
		int64 BoundaryIndex,
		int64 MacroSegment,
		int32 Orientation,
		int32 Offset)
	{
		const uint64 Base = HashCells(
			Seed,
			900ULL + static_cast<uint64>(Orientation),
			CoordKey(BoundaryIndex),
			CoordKey(MacroSegment));
		const double Pattern = HashUnit(Base);

		// A small fraction of block sides open completely into a larger hall.
		if (Pattern < 0.07)
		{
			return EEdgeType::Open;
		}

		const int32 First = HashMod(
			HashCells(Seed, 910ULL + static_cast<uint64>(Orientation), CoordKey(BoundaryIndex), CoordKey(MacroSegment)),
			MacroCells);
		const int32 Second = (First + 1 + HashMod(
			HashCells(Seed, 920ULL + static_cast<uint64>(Orientation), CoordKey(BoundaryIndex), CoordKey(MacroSegment)),
			MacroCells - 1)) % MacroCells;

		if (Pattern < 0.60)
		{
			return Offset == First ? EEdgeType::Door : EEdgeType::Wall;
		}
		if (Pattern < 0.78)
		{
			return Offset == First ? EEdgeType::Open : EEdgeType::Wall;
		}
		if (Pattern < 0.92)
		{
			if (Offset == First) { return EEdgeType::Door; }
			if (Offset == Second) { return EEdgeType::Open; }
			return EEdgeType::Wall;
		}
		return (Offset == First || Offset == Second) ? EEdgeType::Door : EEdgeType::Wall;
	}

	/** Interior 2 m grid edge inside an 8 m macro room block. */
	EEdgeType InteriorEdge(
		uint64 Seed,
		int64 MacroX,
		int64 MacroZ,
		int32 LocalLine,
		int32 LocalOffset,
		int32 Orientation,
		int64 LineCell,
		int64 SpanCell)
	{
		const EArchetype Archetype = BackroomsArchetype(Seed, MacroX, MacroZ);

		// Divides a 4-cell span into two 2-cell halves and leaves one doorway
		// or open arch in the requested half.
		const auto DoorInHalf = [&](int32 HalfStart) -> EEdgeType
		{
			const uint64 SpanHash = HashCells(
				Seed,
				1200ULL + static_cast<uint64>(Orientation) * 17ULL + static_cast<uint64>(Archetype),
				CoordKey(LineCell),
				CoordKey(SpanCell));
			const int32 DoorOffset = HalfStart + HashMod(SpanHash, 2);
			if (LocalOffset != DoorOffset)
			{
				return EEdgeType::Wall;
			}
			const uint64 StyleHash = HashCells(
				Seed,
				1300ULL + static_cast<uint64>(Orientation),
				CoordKey(LineCell),
				CoordKey(SpanCell));
			return (HashMod(StyleHash, 4) == 0) ? EEdgeType::Open : EEdgeType::Door;
		};

		switch (Archetype)
		{
		case EArchetype::HallPillars:
		case EArchetype::HallColumn:
			return EEdgeType::Open;

		case EArchetype::RoomsFour:
			if (LocalLine == 2)
			{
				return DoorInHalf(LocalOffset >= 2 ? 2 : 0);
			}
			return EEdgeType::Open;

		case EArchetype::RoomsTwo:
			if (Orientation == 0 && LocalLine == 2)
			{
				return DoorInHalf(LocalOffset >= 2 ? 2 : 0);
			}
			return EEdgeType::Open;

		case EArchetype::Corridor:
			if (Orientation == 1 && (LocalLine == 1 || LocalLine == 3))
			{
				const uint64 LineHash = HashCells(
					Seed,
					1500ULL + static_cast<uint64>(LocalLine),
					CoordKey(LineCell),
					CoordKey(MacroX));
				const int32 DoorOffset = HashMod(LineHash, MacroCells);
				if (LocalOffset == DoorOffset)
				{
					const uint64 StyleHash = HashCells(
						Seed,
						1520ULL + static_cast<uint64>(LocalLine),
						CoordKey(LineCell),
						CoordKey(MacroX));
					return (HashMod(StyleHash, 4) == 0) ? EEdgeType::Open : EEdgeType::Door;
				}
				// Occasional second opening makes the corridor network less rigid.
				const int32 SecondOffset = HashMod(
					HashCells(Seed, 1530ULL + static_cast<uint64>(LocalLine), CoordKey(LineCell), CoordKey(MacroX)),
					MacroCells);
				if (HashUnit(HashCells(Seed, 1540ULL + static_cast<uint64>(LocalLine), CoordKey(LineCell), CoordKey(MacroX))) < 0.25
					&& LocalOffset == SecondOffset)
				{
					return EEdgeType::Open;
				}
				return EEdgeType::Wall;
			}
			return EEdgeType::Open;

		case EArchetype::OffsetRooms:
			if (Orientation == 0 && LocalLine == 2)
			{
				if (LocalOffset < 2) { return EEdgeType::Open; }
				return DoorInHalf(2);
			}
			if (Orientation == 1 && LocalLine == 2)
			{
				if (LocalOffset >= 2) { return EEdgeType::Open; }
				return DoorInHalf(0);
			}
			return EEdgeType::Open;

		default:
			return EEdgeType::Open;
		}
	}

	/**
	 * Global edge lookup. LineCell and SpanCell are in 2 m grid coordinates:
	 *   Orientation 0: LineCell = X grid line, SpanCell = Z cell.
	 *   Orientation 1: LineCell = Z grid line, SpanCell = X cell.
	 * The result depends only on global coordinates, so chunks always agree.
	 */
	EEdgeType GetEdgeType(uint64 Seed, int64 LineCell, int64 SpanCell, int32 Orientation)
	{
		const int64 LocalLine = FloorMod(LineCell, MacroCells);
		if (LocalLine == 0)
		{
			const int64 BoundaryIndex = FloorDiv(LineCell, MacroCells);
			const int64 MacroSegment = FloorDiv(SpanCell, MacroCells);
			const int32 Offset = static_cast<int32>(SpanCell - MacroSegment * MacroCells);
			return BoundaryEdge(Seed, BoundaryIndex, MacroSegment, Orientation, Offset);
		}

		const int64 MacroX = (Orientation == 0) ? FloorDiv(LineCell, MacroCells) : FloorDiv(SpanCell, MacroCells);
		const int64 MacroZ = (Orientation == 0) ? FloorDiv(SpanCell, MacroCells) : FloorDiv(LineCell, MacroCells);
		const int32 LocalOffset = static_cast<int32>(SpanCell - FloorDiv(SpanCell, MacroCells) * MacroCells);
		return InteriorEdge(
			Seed,
			MacroX,
			MacroZ,
			static_cast<int32>(LocalLine),
			LocalOffset,
			Orientation,
			LineCell,
			SpanCell);
	}

	bool IsOpenHall(EArchetype Archetype)
	{
		return Archetype == EArchetype::HallPillars || Archetype == EArchetype::HallColumn;
	}

	/** Variable wall thickness in metres, constant along a macro wall run. */
	double GetEdgeThickness(uint64 Seed, int64 LineCell, int64 SpanCell, int32 Orientation)
	{
		const int64 LocalLine = FloorMod(LineCell, MacroCells);
		if (LocalLine == 0)
		{
			const int64 BoundaryIndex = FloorDiv(LineCell, MacroCells);
			const int64 MacroSegment = FloorDiv(SpanCell, MacroCells);
			const uint64 Hash = HashCells(
				Seed,
				3000ULL + static_cast<uint64>(Orientation),
				CoordKey(BoundaryIndex),
				CoordKey(MacroSegment));
			const int32 Pick = HashMod(Hash, 100);
			if (Pick < 30) { return 0.12; }
			if (Pick < 55) { return 0.20; }
			if (Pick < 76) { return 0.34; }
			if (Pick < 90) { return 0.55; }
			if (Pick < 97) { return 0.80; }
			return 1.10;
		}

		const int64 MacroX = (Orientation == 0) ? FloorDiv(LineCell, MacroCells) : FloorDiv(SpanCell, MacroCells);
		const int64 MacroZ = (Orientation == 0) ? FloorDiv(SpanCell, MacroCells) : FloorDiv(LineCell, MacroCells);
		const uint64 Hash = HashCells(
			Seed,
			3100ULL + static_cast<uint64>(Orientation) * 17ULL + static_cast<uint64>(LocalLine),
			CoordKey(MacroX),
			CoordKey(MacroZ));
		const int32 Pick = HashMod(Hash, 100);
		if (Pick < 45) { return 0.10; }
		if (Pick < 75) { return 0.14; }
		if (Pick < 92) { return 0.20; }
		if (Pick < 98) { return 0.28; }
		return 0.38;
	}

	struct FImpossibleWallFeature
	{
		bool bEnabled = false;
		double Thickness = 0.0;
		int32 FaceSign = 1;
		int32 ApertureCell = 0;
		int32 ApertureKind = 0;
	};

	/**
	 * Some macro walls between two open halls become massive hollow cores:
	 * a tiny peephole in a 2+ m thick wall reveals a much larger lit room
	 * with columns that has no doorway and cannot be entered normally.
	 */
	FImpossibleWallFeature GetImpossibleWallFeature(
		uint64 Seed,
		int32 Orientation,
		int64 LineCell,
		int64 SegmentStartCell)
	{
		FImpossibleWallFeature Feature;
		if (FloorMod(LineCell, MacroCells) != 0)
		{
			return Feature;
		}

		const int64 BoundaryIndex = FloorDiv(LineCell, MacroCells);
		const int64 SegmentMacro = FloorDiv(SegmentStartCell, MacroCells);

		// Give each macro corner to one orientation so two thick hollow walls
		// never interpenetrate at a corner and create leaking cavities.
		const auto CornerOwnedByVertical = [&](int64 CornerX, int64 CornerZ) -> bool
		{
			const uint64 CornerHash = HashCells(Seed, 7000ULL, CoordKey(CornerX), CoordKey(CornerZ));
			return (CornerHash & 1ULL) == 0;
		};
		if (Orientation == 0)
		{
			if (!CornerOwnedByVertical(BoundaryIndex, SegmentMacro)
				|| !CornerOwnedByVertical(BoundaryIndex, SegmentMacro + 1))
			{
				return Feature;
			}
		}
		else
		{
			if (CornerOwnedByVertical(SegmentMacro, BoundaryIndex)
				|| CornerOwnedByVertical(SegmentMacro + 1, BoundaryIndex))
			{
				return Feature;
			}
		}

		bool bLeftHall = false;
		bool bRightHall = false;
		if (Orientation == 0)
		{
			bLeftHall = IsOpenHall(BackroomsArchetype(Seed, BoundaryIndex - 1, SegmentMacro));
			bRightHall = IsOpenHall(BackroomsArchetype(Seed, BoundaryIndex, SegmentMacro));
		}
		else
		{
			bLeftHall = IsOpenHall(BackroomsArchetype(Seed, SegmentMacro, BoundaryIndex - 1));
			bRightHall = IsOpenHall(BackroomsArchetype(Seed, SegmentMacro, BoundaryIndex));
		}

		// Thick impossible walls are most at home between open halls, but can
		// also replace any other macro boundary with a lower probability.
		const int32 HallCount = (bLeftHall ? 1 : 0) + (bRightHall ? 1 : 0);
		const int32 FeatureChance = (HallCount == 2) ? 45 : ((HallCount == 1) ? 25 : 12);

		const uint64 Hash = HashCells(
			Seed,
			5000ULL + static_cast<uint64>(Orientation),
			CoordKey(BoundaryIndex),
			CoordKey(SegmentMacro));
		if (HashMod(Hash, 100) >= FeatureChance)
		{
			return Feature;
		}

		const uint64 ShapeHash = HashCells(
			Seed,
			5010ULL + static_cast<uint64>(Orientation),
			CoordKey(BoundaryIndex),
			CoordKey(SegmentMacro));
		const double Thickness = 2.10 + HashUnit(ShapeHash) * 0.80;
		const double LineWorld = static_cast<double>(LineCell) * CellSizeMeters;
		const double SegmentStartWorld = static_cast<double>(SegmentStartCell) * CellSizeMeters;
		const double SegmentEndWorld = SegmentStartWorld + MacroCells * CellSizeMeters;
		const double Margin = Thickness * 0.5 + 0.35;

		// Do not swallow the fixed player spawn point.
		if (Orientation == 0)
		{
			if (FMath::Abs(SpawnJavaX - LineWorld) < Margin
				&& SpawnJavaZ > SegmentStartWorld - Margin
				&& SpawnJavaZ < SegmentEndWorld + Margin)
			{
				return Feature;
			}
		}
		else
		{
			if (FMath::Abs(SpawnJavaZ - LineWorld) < Margin
				&& SpawnJavaX > SegmentStartWorld - Margin
				&& SpawnJavaX < SegmentEndWorld + Margin)
			{
				return Feature;
			}
		}

		Feature.bEnabled = true;
		Feature.Thickness = Thickness;
		Feature.FaceSign = ((ShapeHash >> 8) & 1ULL) ? 1 : -1;
		Feature.ApertureCell = HashMod(ShapeHash >> 12, MacroCells);
		Feature.ApertureKind = HashMod(ShapeHash >> 16, 3);
		return Feature;
	}

	struct FSectionMesh
	{
		TArray<FVector> Vertices;
		TArray<int32> Triangles;
		TArray<FVector> Normals;
		TArray<FVector2D> UVs;
		TArray<FProcMeshTangent> Tangents;

		void Reset()
		{
			Vertices.Reset();
			Triangles.Reset();
			Normals.Reset();
			UVs.Reset();
			Tangents.Reset();
		}
	};

	struct FChunkMeshBuilder
	{
		FSectionMesh Sections[Sec_Count];
		double ChunkOriginX = 0.0;
		double ChunkOriginZ = 0.0;

		// Java world position in metres, Java normal and the section to add to.
		void AddQuad(
			int32 SectionIndex,
			const FVector& A,
			const FVector& B,
			const FVector& C,
			const FVector& D,
			const FVector& Normal)
		{
			FSectionMesh& Section = Sections[SectionIndex];

			// World-space planar tangent frame, identical to closesthit.rchit.
			FVector ReferenceTangent;
			if (FMath::Abs(Normal.Y) > 0.5)
			{
				ReferenceTangent = FVector(1.0, 0.0, 0.0);
			}
			else if (FMath::Abs(Normal.X) > 0.5)
			{
				ReferenceTangent = FVector(0.0, 0.0, 1.0);
			}
			else
			{
				ReferenceTangent = FVector(1.0, 0.0, 0.0);
			}

			const FVector Tangent = (ReferenceTangent - Normal * FVector::DotProduct(Normal, ReferenceTangent)).GetSafeNormal();
			const FVector Bitangent = FVector::CrossProduct(Normal, Tangent);

			const FVector UNormal = ToUEDir(Normal.X, Normal.Y, Normal.Z);
			const FVector UTangent = ToUEDir(Tangent.X, Tangent.Y, Tangent.Z);
			const FVector UBitangent = ToUEDir(Bitangent.X, Bitangent.Y, Bitangent.Z);

			// The Java -> Unreal coordinate swap reflects handedness, so the
			// mapped bitangent is opposite the default cross(Normal, TangentX).
			const FVector DefaultBitangent = FVector::CrossProduct(UNormal, UTangent);
			const bool bFlipTangentY = FVector::DotProduct(DefaultBitangent, UBitangent) < 0.0;

			// Keep triangle winding clockwise when viewed from the face normal
			// side, so Unreal's two-sided normal flipping stays correct.
			const FVector UEA = ToUEDir(A.X, A.Y, A.Z);
			const FVector UEB = ToUEDir(B.X, B.Y, B.Z);
			const FVector UEC = ToUEDir(C.X, C.Y, C.Z);
			const FVector WindingCross = FVector::CrossProduct(UEB - UEA, UEC - UEA);
			const bool bReverseWinding = FVector::DotProduct(WindingCross, UNormal) > 0.0;

			const int32 First = Section.Vertices.Num();
			const FVector Points[4] = {A, B, C, D};
			for (const FVector& P : Points)
			{
				const FVector LocalPos = FVector(
					(P.X - ChunkOriginX) * 100.0,
					(P.Z - ChunkOriginZ) * 100.0,
					P.Y * 100.0);

				const FVector2D UV(
					FVector::DotProduct(P, Tangent) * TextureScale,
					FVector::DotProduct(P, Bitangent) * TextureScale);

				Section.Vertices.Add(LocalPos);
				Section.Normals.Add(UNormal);
				Section.UVs.Add(UV);
				Section.Tangents.Add(FProcMeshTangent(UTangent, bFlipTangentY));
			}

			if (!bReverseWinding)
			{
				Section.Triangles.Add(First);
				Section.Triangles.Add(First + 1);
				Section.Triangles.Add(First + 2);
				Section.Triangles.Add(First);
				Section.Triangles.Add(First + 2);
				Section.Triangles.Add(First + 3);
			}
			else
			{
				Section.Triangles.Add(First);
				Section.Triangles.Add(First + 2);
				Section.Triangles.Add(First + 1);
				Section.Triangles.Add(First);
				Section.Triangles.Add(First + 3);
				Section.Triangles.Add(First + 2);
			}
		}
	};

	// Solid wall helpers. All coordinates are Java metres.
	void AddXFacePair(
		FChunkMeshBuilder& Builder,
		double X,
		double Z0,
		double Z1,
		double Y0,
		double Y1,
		double HalfThickness)
	{
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(X + HalfThickness, Y0, Z0),
			FVector(X + HalfThickness, Y1, Z0),
			FVector(X + HalfThickness, Y1, Z1),
			FVector(X + HalfThickness, Y0, Z1),
			FVector(1.0, 0.0, 0.0));
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(X - HalfThickness, Y0, Z1),
			FVector(X - HalfThickness, Y1, Z1),
			FVector(X - HalfThickness, Y1, Z0),
			FVector(X - HalfThickness, Y0, Z0),
			FVector(-1.0, 0.0, 0.0));
	}

	void AddZFacePair(
		FChunkMeshBuilder& Builder,
		double Z,
		double X0,
		double X1,
		double Y0,
		double Y1,
		double HalfThickness)
	{
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(X0, Y0, Z - HalfThickness),
			FVector(X1, Y0, Z - HalfThickness),
			FVector(X1, Y1, Z - HalfThickness),
			FVector(X0, Y1, Z - HalfThickness),
			FVector(0.0, 0.0, -1.0));
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(X0, Y0, Z + HalfThickness),
			FVector(X1, Y0, Z + HalfThickness),
			FVector(X1, Y1, Z + HalfThickness),
			FVector(X0, Y1, Z + HalfThickness),
			FVector(0.0, 0.0, 1.0));
	}

	void AddZEndCap(
		FChunkMeshBuilder& Builder,
		double X,
		double HalfThickness,
		double Z,
		double Y0,
		double Y1,
		double NormalZ)
	{
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(X - HalfThickness, Y0, Z),
			FVector(X + HalfThickness, Y0, Z),
			FVector(X + HalfThickness, Y1, Z),
			FVector(X - HalfThickness, Y1, Z),
			FVector(0.0, 0.0, NormalZ));
	}

	void AddXEndCap(
		FChunkMeshBuilder& Builder,
		double Z,
		double HalfThickness,
		double X,
		double Y0,
		double Y1,
		double NormalX)
	{
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(X, Y0, Z - HalfThickness),
			FVector(X, Y1, Z - HalfThickness),
			FVector(X, Y1, Z + HalfThickness),
			FVector(X, Y0, Z + HalfThickness),
			FVector(NormalX, 0.0, 0.0));
	}

	void GenerateVerticalEdge(
		FChunkMeshBuilder& Builder,
		double X,
		double Z,
		EEdgeType Type,
		double ThicknessMeters)
	{
		const double H = ThicknessMeters * 0.5;
		const double Z0 = Z;
		const double Z1 = Z + CellSizeMeters;

		const auto Segment = [&](double SZ0, double SZ1, double SY0, double SY1, bool bEndCaps, bool bUnderside)
		{
			AddXFacePair(Builder, X, SZ0, SZ1, SY0, SY1, H);
			if (bEndCaps)
			{
				AddZEndCap(Builder, X, H, SZ0, SY0, SY1, -1.0);
				AddZEndCap(Builder, X, H, SZ1, SY0, SY1, 1.0);
			}
			if (bUnderside)
			{
				Builder.AddQuad(
					Sec_Wallpaper,
					FVector(X - H, SY0, SZ0),
					FVector(X - H, SY0, SZ1),
					FVector(X + H, SY0, SZ1),
					FVector(X + H, SY0, SZ0),
					FVector(0.0, -1.0, 0.0));
			}
		};

		if (Type == EEdgeType::Wall)
		{
			Segment(Z0, Z1, 0.0, WallHeightMeters, true, false);
			return;
		}

		const double SideWidth = (CellSizeMeters - DoorWidthMeters) * 0.5;
		// Left and right jambs, then the lintel above the opening.
		Segment(Z0, Z0 + SideWidth, 0.0, WallHeightMeters, true, false);
		Segment(Z0 + SideWidth + DoorWidthMeters, Z1, 0.0, WallHeightMeters, true, false);
		Segment(
			Z0 + SideWidth,
			Z0 + SideWidth + DoorWidthMeters,
			DoorHeightMeters,
			WallHeightMeters,
			false,
			true);
	}

	void GenerateHorizontalEdge(
		FChunkMeshBuilder& Builder,
		double X,
		double Z,
		EEdgeType Type,
		double ThicknessMeters)
	{
		const double H = ThicknessMeters * 0.5;
		const double X0 = X;
		const double X1 = X + CellSizeMeters;

		const auto Segment = [&](double SX0, double SX1, double SY0, double SY1, bool bEndCaps, bool bUnderside)
		{
			AddZFacePair(Builder, Z, SX0, SX1, SY0, SY1, H);
			if (bEndCaps)
			{
				AddXEndCap(Builder, Z, H, SX0, SY0, SY1, -1.0);
				AddXEndCap(Builder, Z, H, SX1, SY0, SY1, 1.0);
			}
			if (bUnderside)
			{
				Builder.AddQuad(
					Sec_Wallpaper,
					FVector(SX0, SY0, Z - H),
					FVector(SX1, SY0, Z - H),
					FVector(SX1, SY0, Z + H),
					FVector(SX0, SY0, Z + H),
					FVector(0.0, -1.0, 0.0));
			}
		};

		if (Type == EEdgeType::Wall)
		{
			Segment(X0, X1, 0.0, WallHeightMeters, true, false);
			return;
		}

		const double SideWidth = (CellSizeMeters - DoorWidthMeters) * 0.5;
		Segment(X0, X0 + SideWidth, 0.0, WallHeightMeters, true, false);
		Segment(X0 + SideWidth + DoorWidthMeters, X1, 0.0, WallHeightMeters, true, false);
		Segment(
			X0 + SideWidth,
			X0 + SideWidth + DoorWidthMeters,
			DoorHeightMeters,
			WallHeightMeters,
			false,
			true);
	}

	void AddColumn(FChunkMeshBuilder& Builder, double X, double Z, double SizeMeters = PillarSizeMeters)
	{
		const double Half = SizeMeters * 0.5;
		AddXFacePair(Builder, X, Z - Half, Z + Half, 0.0, WallHeightMeters, Half);
		AddZFacePair(Builder, Z, X - Half, X + Half, 0.0, WallHeightMeters, Half);
	}

	/** Vertical wallpaper face at constant X, optionally with a rectangular hole. */
	void AddFaceWithHoleX(
		FChunkMeshBuilder& Builder,
		double X,
		double NormalX,
		double Z0,
		double Z1,
		double Y0,
		double Y1,
		bool bHasHole,
		double HoleZ0 = 0.0,
		double HoleZ1 = 0.0,
		double HoleY0 = 0.0,
		double HoleY1 = 0.0)
	{
		const auto AddRect = [&](double RZ0, double RZ1, double RY0, double RY1)
		{
			if (RZ1 <= RZ0 + 1e-4 || RY1 <= RY0 + 1e-4)
			{
				return;
			}
			Builder.AddQuad(
				Sec_Wallpaper,
				FVector(X, RY0, RZ0),
				FVector(X, RY1, RZ0),
				FVector(X, RY1, RZ1),
				FVector(X, RY0, RZ1),
				FVector(NormalX, 0.0, 0.0));
		};

		if (!bHasHole)
		{
			AddRect(Z0, Z1, Y0, Y1);
			return;
		}
		AddRect(Z0, HoleZ0, Y0, Y1);
		AddRect(HoleZ1, Z1, Y0, Y1);
		AddRect(HoleZ0, HoleZ1, Y0, HoleY0);
		AddRect(HoleZ0, HoleZ1, HoleY1, Y1);
	}

	/** Horizontal-facing wallpaper face at constant Z, optionally with a hole. */
	void AddFaceWithHoleZ(
		FChunkMeshBuilder& Builder,
		double Z,
		double NormalZ,
		double X0,
		double X1,
		double Y0,
		double Y1,
		bool bHasHole,
		double HoleX0 = 0.0,
		double HoleX1 = 0.0,
		double HoleY0 = 0.0,
		double HoleY1 = 0.0)
	{
		const auto AddRect = [&](double RX0, double RX1, double RY0, double RY1)
		{
			if (RX1 <= RX0 + 1e-4 || RY1 <= RY0 + 1e-4)
			{
				return;
			}
			Builder.AddQuad(
				Sec_Wallpaper,
				FVector(RX0, RY0, Z),
				FVector(RX1, RY0, Z),
				FVector(RX1, RY1, Z),
				FVector(RX0, RY1, Z),
				FVector(0.0, 0.0, NormalZ));
		};

		if (!bHasHole)
		{
			AddRect(X0, X1, Y0, Y1);
			return;
		}
		AddRect(X0, HoleX0, Y0, Y1);
		AddRect(HoleX1, X1, Y0, Y1);
		AddRect(HoleX0, HoleX1, Y0, HoleY0);
		AddRect(HoleX0, HoleX1, HoleY1, Y1);
	}

	void GetApertureDimensions(int32 Kind, double& OutWidth, double& OutHeight, double& OutCenterY)
	{
		switch (Kind % 3)
		{
		case 0: // letterbox slit
			OutWidth = 0.62;
			OutHeight = 0.22;
			OutCenterY = 1.60;
			break;
		case 1: // small square hatch
			OutWidth = 0.34;
			OutHeight = 0.34;
			OutCenterY = 1.55;
			break;
		default: // tall narrow peephole
			OutWidth = 0.22;
			OutHeight = 0.55;
			OutCenterY = 1.50;
			break;
		}
	}

	/** Thick hollow wall running along Z (vertical grid line) with a peephole. */
	void GenerateImpossibleVerticalFeature(
		FChunkMeshBuilder& Builder,
		double LineX,
		double Z0,
		double Z1,
		const FImpossibleWallFeature& Feature)
	{
		const double OuterHalf = Feature.Thickness * 0.5;
		constexpr double Shell = 0.28;
		constexpr double EndShell = 0.35;
		const double InnerHalf = FMath::Max(OuterHalf - Shell, 0.45);
		const double InnerZ0 = Z0 + EndShell;
		const double InnerZ1 = Z1 - EndShell;
		const double Y0 = 0.0;
		const double Y1 = WallHeightMeters;

		double HoleWidth = 0.0;
		double HoleHeight = 0.0;
		double HoleCenterY = 0.0;
		GetApertureDimensions(Feature.ApertureKind, HoleWidth, HoleHeight, HoleCenterY);
		const double HoleCenterZ = Z0 + (Feature.ApertureCell * 2.0 + 1.0);
		const double HoleZ0 = HoleCenterZ - HoleWidth * 0.5;
		const double HoleZ1 = HoleCenterZ + HoleWidth * 0.5;
		const double HoleY0 = HoleCenterY - HoleHeight * 0.5;
		const double HoleY1 = HoleCenterY + HoleHeight * 0.5;

		// Outer shell faces (the chosen face gets the aperture cutout).
		AddFaceWithHoleX(
			Builder, LineX + OuterHalf, 1.0, Z0, Z1, Y0, Y1,
			Feature.FaceSign > 0, HoleZ0, HoleZ1, HoleY0, HoleY1);
		AddFaceWithHoleX(
			Builder, LineX - OuterHalf, -1.0, Z0, Z1, Y0, Y1,
			Feature.FaceSign < 0, HoleZ0, HoleZ1, HoleY0, HoleY1);

		// Hollow chamber walls, facing inward.
		AddFaceWithHoleX(
			Builder, LineX + InnerHalf, -1.0, InnerZ0, InnerZ1, Y0, Y1,
			Feature.FaceSign > 0, HoleZ0, HoleZ1, HoleY0, HoleY1);
		AddFaceWithHoleX(
			Builder, LineX - InnerHalf, 1.0, InnerZ0, InnerZ1, Y0, Y1,
			Feature.FaceSign < 0, HoleZ0, HoleZ1, HoleY0, HoleY1);
		AddFaceWithHoleZ(Builder, InnerZ0, 1.0, LineX - InnerHalf, LineX + InnerHalf, Y0, Y1, false);
		AddFaceWithHoleZ(Builder, InnerZ1, -1.0, LineX - InnerHalf, LineX + InnerHalf, Y0, Y1, false);

		// Outer end caps.
		AddFaceWithHoleZ(Builder, Z0, -1.0, LineX - OuterHalf, LineX + OuterHalf, Y0, Y1, false);
		AddFaceWithHoleZ(Builder, Z1, 1.0, LineX - OuterHalf, LineX + OuterHalf, Y0, Y1, false);

		// Tunnel sides through the shell to the chamber.
		const double OuterX = LineX + Feature.FaceSign * OuterHalf;
		const double InnerX = LineX + Feature.FaceSign * InnerHalf;
		const double TX0 = FMath::Min(OuterX, InnerX);
		const double TX1 = FMath::Max(OuterX, InnerX);
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(TX0, HoleY1, HoleZ0),
			FVector(TX1, HoleY1, HoleZ0),
			FVector(TX1, HoleY1, HoleZ1),
			FVector(TX0, HoleY1, HoleZ1),
			FVector(0.0, -1.0, 0.0));
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(TX0, HoleY0, HoleZ0),
			FVector(TX1, HoleY0, HoleZ0),
			FVector(TX1, HoleY0, HoleZ1),
			FVector(TX0, HoleY0, HoleZ1),
			FVector(0.0, 1.0, 0.0));
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(TX0, HoleY0, HoleZ0),
			FVector(TX0, HoleY1, HoleZ0),
			FVector(TX1, HoleY1, HoleZ0),
			FVector(TX1, HoleY0, HoleZ0),
			FVector(0.0, 0.0, 1.0));
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(TX0, HoleY0, HoleZ1),
			FVector(TX0, HoleY1, HoleZ1),
			FVector(TX1, HoleY1, HoleZ1),
			FVector(TX1, HoleY0, HoleZ1),
			FVector(0.0, 0.0, -1.0));

		// Columns inside the oversized hidden chamber.
		AddColumn(Builder, LineX, InnerZ0 + (InnerZ1 - InnerZ0) * 0.30, 0.32);
		AddColumn(Builder, LineX, InnerZ0 + (InnerZ1 - InnerZ0) * 0.70, 0.32);
	}

	/** Thick hollow wall running along X (horizontal grid line) with a peephole. */
	void GenerateImpossibleHorizontalFeature(
		FChunkMeshBuilder& Builder,
		double LineZ,
		double X0,
		double X1,
		const FImpossibleWallFeature& Feature)
	{
		const double OuterHalf = Feature.Thickness * 0.5;
		constexpr double Shell = 0.28;
		constexpr double EndShell = 0.35;
		const double InnerHalf = FMath::Max(OuterHalf - Shell, 0.45);
		const double InnerX0 = X0 + EndShell;
		const double InnerX1 = X1 - EndShell;
		const double Y0 = 0.0;
		const double Y1 = WallHeightMeters;

		double HoleWidth = 0.0;
		double HoleHeight = 0.0;
		double HoleCenterY = 0.0;
		GetApertureDimensions(Feature.ApertureKind, HoleWidth, HoleHeight, HoleCenterY);
		const double HoleCenterX = X0 + (Feature.ApertureCell * 2.0 + 1.0);
		const double HoleX0 = HoleCenterX - HoleWidth * 0.5;
		const double HoleX1 = HoleCenterX + HoleWidth * 0.5;
		const double HoleY0 = HoleCenterY - HoleHeight * 0.5;
		const double HoleY1 = HoleCenterY + HoleHeight * 0.5;

		AddFaceWithHoleZ(
			Builder, LineZ + OuterHalf, 1.0, X0, X1, Y0, Y1,
			Feature.FaceSign > 0, HoleX0, HoleX1, HoleY0, HoleY1);
		AddFaceWithHoleZ(
			Builder, LineZ - OuterHalf, -1.0, X0, X1, Y0, Y1,
			Feature.FaceSign < 0, HoleX0, HoleX1, HoleY0, HoleY1);

		AddFaceWithHoleZ(
			Builder, LineZ + InnerHalf, -1.0, InnerX0, InnerX1, Y0, Y1,
			Feature.FaceSign > 0, HoleX0, HoleX1, HoleY0, HoleY1);
		AddFaceWithHoleZ(
			Builder, LineZ - InnerHalf, 1.0, InnerX0, InnerX1, Y0, Y1,
			Feature.FaceSign < 0, HoleX0, HoleX1, HoleY0, HoleY1);
		AddFaceWithHoleX(Builder, InnerX0, 1.0, LineZ - InnerHalf, LineZ + InnerHalf, Y0, Y1, false);
		AddFaceWithHoleX(Builder, InnerX1, -1.0, LineZ - InnerHalf, LineZ + InnerHalf, Y0, Y1, false);

		AddFaceWithHoleX(Builder, X0, -1.0, LineZ - OuterHalf, LineZ + OuterHalf, Y0, Y1, false);
		AddFaceWithHoleX(Builder, X1, 1.0, LineZ - OuterHalf, LineZ + OuterHalf, Y0, Y1, false);

		const double OuterZ = LineZ + Feature.FaceSign * OuterHalf;
		const double InnerZ = LineZ + Feature.FaceSign * InnerHalf;
		const double TZ0 = FMath::Min(OuterZ, InnerZ);
		const double TZ1 = FMath::Max(OuterZ, InnerZ);
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(HoleX0, HoleY1, TZ0),
			FVector(HoleX1, HoleY1, TZ0),
			FVector(HoleX1, HoleY1, TZ1),
			FVector(HoleX0, HoleY1, TZ1),
			FVector(0.0, -1.0, 0.0));
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(HoleX0, HoleY0, TZ0),
			FVector(HoleX1, HoleY0, TZ0),
			FVector(HoleX1, HoleY0, TZ1),
			FVector(HoleX0, HoleY0, TZ1),
			FVector(0.0, 1.0, 0.0));
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(HoleX0, HoleY0, TZ0),
			FVector(HoleX0, HoleY1, TZ0),
			FVector(HoleX0, HoleY1, TZ1),
			FVector(HoleX0, HoleY0, TZ1),
			FVector(1.0, 0.0, 0.0));
		Builder.AddQuad(
			Sec_Wallpaper,
			FVector(HoleX1, HoleY0, TZ0),
			FVector(HoleX1, HoleY1, TZ0),
			FVector(HoleX1, HoleY1, TZ1),
			FVector(HoleX1, HoleY0, TZ1),
			FVector(-1.0, 0.0, 0.0));

		AddColumn(Builder, InnerX0 + (InnerX1 - InnerX0) * 0.30, LineZ, 0.32);
		AddColumn(Builder, InnerX0 + (InnerX1 - InnerX0) * 0.70, LineZ, 0.32);
	}

	int32 ChebyshevDistance(const FIntPoint& A, const FIntPoint& B)
	{
		return FMath::Max(FMath::Abs(A.X - B.X), FMath::Abs(A.Y - B.Y));
	}

	int32 ChunkDistanceSquared(const FIntPoint& A, const FIntPoint& B)
	{
		const int32 DX = A.X - B.X;
		const int32 DZ = A.Y - B.Y;
		return DX * DX + DZ * DZ;
	}
}

AOpenBackroomsWorld::AOpenBackroomsWorld()
{
	PrimaryActorTick.bCanEverTick = true;
	PrimaryActorTick.bStartWithTickEnabled = true;

	SceneRoot = CreateDefaultSubobject<USceneComponent>(TEXT("Root"));
	RootComponent = SceneRoot;
}

void AOpenBackroomsWorld::BeginPlay()
{
	Super::BeginPlay();

	InitializeLightPool();

	LastPlayerChunk = GetPlayerChunk();
	bHasPlayerChunk = true;

	// Build the starting 5 x 5 chunk neighbourhood immediately so the player
	// never sees the streaming boundary at startup.
	for (int32 DZ = -ChunkLoadingRadius; DZ <= ChunkLoadingRadius; ++DZ)
	{
		for (int32 DX = -ChunkLoadingRadius; DX <= ChunkLoadingRadius; ++DX)
		{
			BuildChunk(FIntPoint(LastPlayerChunk.X + DX, LastPlayerChunk.Y + DZ));
		}
	}

	RefreshActiveLights();

	UE_LOG(LogTemp, Log, TEXT("OpenBackrooms: streamed %d chunks around (%d,%d) with %d active panel lights (pool %d)."),
		LoadedChunks.Num(), LastPlayerChunk.X, LastPlayerChunk.Y, ActiveLightCount, PanelLights.Num());
}

void AOpenBackroomsWorld::InitializeLightPool()
{
	UMaterialInterface* WallpaperMat = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Materials/MI_Wallpaper.MI_Wallpaper"));
	UMaterialInterface* CarpetMat = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Materials/MI_Carpet.MI_Carpet"));
	UMaterialInterface* CeilingMat = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Materials/MI_Ceiling.MI_Ceiling"));
	UMaterialInterface* LightPanelMat = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Materials/M_LightPanel.M_LightPanel"));

	if (!WallpaperMat || !CarpetMat || !CeilingMat || !LightPanelMat)
	{
		UE_LOG(LogTemp, Error, TEXT("OpenBackrooms: missing generated material assets (Wallpaper=%s Carpet=%s Ceiling=%s Panel=%s). Run Scripts/build_content.py."),
			WallpaperMat ? TEXT("ok") : TEXT("null"),
			CarpetMat ? TEXT("ok") : TEXT("null"),
			CeilingMat ? TEXT("ok") : TEXT("null"),
			LightPanelMat ? TEXT("ok") : TEXT("null"));
	}

	// Cache the section materials on the actor so BuildChunk does not reload
	// them for every streamed chunk.
	SectionMaterials = {
		WallpaperMat,
		CarpetMat,
		CeilingMat,
		LightPanelMat
	};

	// The pool is intentionally sized to the active neighbourhood only.
	const int32 SideChunks = ActiveLightChunkRadius * 2 + 1;
	const int32 PoolSize = SideChunks * SideChunks * LightTilesPerChunk;
	PanelLights.Reserve(PoolSize);

	const float SourceExtentCm = LightPanelSizeMeters * 0.9f * 100.0f;
	const FLinearColor LightColor(
		LightRadianceR / LightRadianceR,
		LightRadianceG / LightRadianceR,
		LightRadianceB / LightRadianceR,
		1.0f);

	for (int32 Index = 0; Index < PoolSize; ++Index)
	{
		URectLightComponent* Light = NewObject<URectLightComponent>(this);
		check(Light != nullptr);
		Light->SetMobility(EComponentMobility::Movable);
		Light->SetupAttachment(SceneRoot);
		AddInstanceComponent(Light);

		Light->SetRelativeLocationAndRotation(FVector::ZeroVector, FRotator(-90.0f, 0.0f, 0.0f));
		Light->SourceWidth = SourceExtentCm;
		Light->SourceHeight = SourceExtentCm;
		Light->AttenuationRadius = CVarBackroomsLightRadius.GetValueOnGameThread();
		Light->IntensityUnits = ELightUnits::Nits;
		Light->Intensity = LightRadianceR * CVarBackroomsLightScale.GetValueOnGameThread();
		Light->LightColor = LightColor.ToFColor(true);
		Light->CastShadows = false;
		Light->bAffectReflection = true;
		Light->bAffectGlobalIllumination = true;
		Light->RegisterComponent();
		Light->SetVisibility(false);

		PanelLights.Add(Light);
	}
}

FIntPoint AOpenBackroomsWorld::GetPlayerChunk() const
{
	FVector Location = FVector::ZeroVector;
	if (const UWorld* World = GetWorld())
	{
		if (const APlayerController* PC = World->GetFirstPlayerController())
		{
			if (const APawn* Pawn = PC->GetPawn())
			{
				Location = Pawn->GetActorLocation();
			}
		}
	}

	const double ChunkSizeCm = ChunkSizeMeters * 100.0;
	const int32 ChunkX = static_cast<int32>(FMath::FloorToDouble(Location.X / ChunkSizeCm));
	const int32 ChunkZ = static_cast<int32>(FMath::FloorToDouble(Location.Y / ChunkSizeCm));
	return FIntPoint(ChunkX, ChunkZ);
}

FBackroomsChunkData* AOpenBackroomsWorld::FindChunk(const FIntPoint& ChunkCoord)
{
	for (FBackroomsChunkData& Data : LoadedChunks)
	{
		if (Data.Coord == ChunkCoord)
		{
			return &Data;
		}
	}
	return nullptr;
}

void AOpenBackroomsWorld::BuildChunk(const FIntPoint& ChunkCoord)
{
	const double OriginX = static_cast<double>(ChunkCoord.X) * ChunkSizeMeters;
	const double OriginZ = static_cast<double>(ChunkCoord.Y) * ChunkSizeMeters;
	const int64 StartCellX = static_cast<int64>(ChunkCoord.X) * CellsPerChunk;
	const int64 StartCellZ = static_cast<int64>(ChunkCoord.Y) * CellsPerChunk;
	const int64 StartTileX = static_cast<int64>(ChunkCoord.X) * TilesPerChunk;
	const int64 StartTileZ = static_cast<int64>(ChunkCoord.Y) * TilesPerChunk;

	FChunkMeshBuilder Builder;
	Builder.ChunkOriginX = OriginX;
	Builder.ChunkOriginZ = OriginZ;

	TArray<FVector> PanelPositions;
	PanelPositions.Reserve(LightTilesPerChunk);

	// Carpet floors, one quad per 2 m cell.
	for (int32 LocalZ = 0; LocalZ < CellsPerChunk; ++LocalZ)
	{
		for (int32 LocalX = 0; LocalX < CellsPerChunk; ++LocalX)
		{
			const double X0 = OriginX + LocalX * CellSizeMeters;
			const double Z0 = OriginZ + LocalZ * CellSizeMeters;
			const double X1 = X0 + CellSizeMeters;
			const double Z1 = Z0 + CellSizeMeters;

			Builder.AddQuad(
				Sec_Carpet,
				FVector(X0, 0.0, Z0),
				FVector(X0, 0.0, Z1),
				FVector(X1, 0.0, Z1),
				FVector(X1, 0.0, Z0),
				FVector(0.0, 1.0, 0.0));
		}
	}

	// Ceiling tiles and flush light panels. The ceiling tile is emitted under
	// every panel too, so there is no dark gap around the 42 cm luminaire.
	const float HalfPanel = LightPanelSizeMeters * 0.5f;
	for (int32 TileZ = 0; TileZ < TilesPerChunk; ++TileZ)
	{
		for (int32 TileX = 0; TileX < TilesPerChunk; ++TileX)
		{
			const int64 GlobalTileX = StartTileX + TileX;
			const int64 GlobalTileZ = StartTileZ + TileZ;

			const double X0 = OriginX + TileX * CeilingTileSizeMeters;
			const double Z0 = OriginZ + TileZ * CeilingTileSizeMeters;
			const double X1 = X0 + CeilingTileSizeMeters;
			const double Z1 = Z0 + CeilingTileSizeMeters;

			// Full ceiling substrate (both normal tiles and tiles with panels).
			Builder.AddQuad(
				Sec_Ceiling,
				FVector(X0, WallHeightMeters, Z0),
				FVector(X1, WallHeightMeters, Z0),
				FVector(X1, WallHeightMeters, Z1),
				FVector(X0, WallHeightMeters, Z1),
				FVector(0.0, -1.0, 0.0));

			const bool bLightTile =
				FloorMod(GlobalTileX, LightTileInterval) == LightTileInterval / 2 &&
				FloorMod(GlobalTileZ, LightTileInterval) == LightTileInterval / 2;

			if (!bLightTile)
			{
				continue;
			}

			const double CenterX = (X0 + X1) * 0.5;
			const double CenterZ = (Z0 + Z1) * 0.5;
			const double PanelY = static_cast<double>(WallHeightMeters - LightPanelDropMeters);

			Builder.AddQuad(
				Sec_LightPanel,
				FVector(CenterX - HalfPanel, PanelY, CenterZ - HalfPanel),
				FVector(CenterX + HalfPanel, PanelY, CenterZ - HalfPanel),
				FVector(CenterX + HalfPanel, PanelY, CenterZ + HalfPanel),
				FVector(CenterX - HalfPanel, PanelY, CenterZ + HalfPanel),
				FVector(0.0, -1.0, 0.0));

			const double LightY = static_cast<double>(WallHeightMeters - AreaLightDropMeters);
			PanelPositions.Add(ToUE(CenterX, LightY, CenterZ));
		}
	}

	// Walls are solid boxes with thickness that varies per 8 m macro wall run.
	// Each chunk owns the grid lines StartCell..StartCell+7; the east and south
	// boundary lines belong to the neighbouring chunks. Macro-boundary line
	// sections (every 4 cells) can instead become a thick hollow impossible
	// wall containing a hidden room visible through a small aperture.
	for (int32 LocalLineX = 0; LocalLineX < CellsPerChunk; ++LocalLineX)
	{
		const int64 GlobalLineCellX = StartCellX + LocalLineX;
		const double WorldLineX = static_cast<double>(GlobalLineCellX) * CellSizeMeters;
		const bool bMacroBoundary = FloorMod(GlobalLineCellX, MacroCells) == 0;

		for (int32 SegmentStart = 0; SegmentStart < CellsPerChunk; SegmentStart += MacroCells)
		{
			if (bMacroBoundary)
			{
				const int64 SegmentGlobalStartZ = StartCellZ + SegmentStart;
				const FImpossibleWallFeature Feature =
					GetImpossibleWallFeature(WorldSeed, 0, GlobalLineCellX, SegmentGlobalStartZ);
				if (Feature.bEnabled)
				{
					const double Z0 = static_cast<double>(SegmentGlobalStartZ) * CellSizeMeters;
					const double Z1 = Z0 + MacroCells * CellSizeMeters;
					GenerateImpossibleVerticalFeature(Builder, WorldLineX, Z0, Z1, Feature);
					continue;
				}
			}

			const int32 SegmentEnd = bMacroBoundary ? SegmentStart + MacroCells : CellsPerChunk;
			for (int32 LocalZ = SegmentStart; LocalZ < SegmentEnd; ++LocalZ)
			{
				const int64 GlobalCellZ = StartCellZ + LocalZ;
				const EEdgeType Edge = GetEdgeType(WorldSeed, GlobalLineCellX, GlobalCellZ, 0);
				if (Edge == EEdgeType::Open)
				{
					continue;
				}
				const double Thickness = GetEdgeThickness(WorldSeed, GlobalLineCellX, GlobalCellZ, 0);
				GenerateVerticalEdge(
					Builder,
					WorldLineX,
					static_cast<double>(GlobalCellZ) * CellSizeMeters,
					Edge,
					Thickness);
			}

			if (!bMacroBoundary)
			{
				break;
			}
		}
	}

	for (int32 LocalLineZ = 0; LocalLineZ < CellsPerChunk; ++LocalLineZ)
	{
		const int64 GlobalLineCellZ = StartCellZ + LocalLineZ;
		const double WorldLineZ = static_cast<double>(GlobalLineCellZ) * CellSizeMeters;
		const bool bMacroBoundary = FloorMod(GlobalLineCellZ, MacroCells) == 0;

		for (int32 SegmentStart = 0; SegmentStart < CellsPerChunk; SegmentStart += MacroCells)
		{
			if (bMacroBoundary)
			{
				const int64 SegmentGlobalStartX = StartCellX + SegmentStart;
				const FImpossibleWallFeature Feature =
					GetImpossibleWallFeature(WorldSeed, 1, GlobalLineCellZ, SegmentGlobalStartX);
				if (Feature.bEnabled)
				{
					const double X0 = static_cast<double>(SegmentGlobalStartX) * CellSizeMeters;
					const double X1 = X0 + MacroCells * CellSizeMeters;
					GenerateImpossibleHorizontalFeature(Builder, WorldLineZ, X0, X1, Feature);
					continue;
				}
			}

			const int32 SegmentEnd = bMacroBoundary ? SegmentStart + MacroCells : CellsPerChunk;
			for (int32 LocalX = SegmentStart; LocalX < SegmentEnd; ++LocalX)
			{
				const int64 GlobalCellX = StartCellX + LocalX;
				const EEdgeType Edge = GetEdgeType(WorldSeed, GlobalLineCellZ, GlobalCellX, 1);
				if (Edge == EEdgeType::Open)
				{
					continue;
				}
				const double Thickness = GetEdgeThickness(WorldSeed, GlobalLineCellZ, GlobalCellX, 1);
				GenerateHorizontalEdge(
					Builder,
					static_cast<double>(GlobalCellX) * CellSizeMeters,
					WorldLineZ,
					Edge,
					Thickness);
			}

			if (!bMacroBoundary)
			{
				break;
			}
		}
	}

	// Square wallpaper-covered columns in open halls.
	const int64 MacroBaseX = static_cast<int64>(ChunkCoord.X) * 2;
	const int64 MacroBaseZ = static_cast<int64>(ChunkCoord.Y) * 2;
	for (int32 LocalMacroZ = 0; LocalMacroZ < 2; ++LocalMacroZ)
	{
		for (int32 LocalMacroX = 0; LocalMacroX < 2; ++LocalMacroX)
		{
			const int64 MacroX = MacroBaseX + LocalMacroX;
			const int64 MacroZ = MacroBaseZ + LocalMacroZ;
			const double MacroOriginX = static_cast<double>(MacroX * MacroCells) * CellSizeMeters;
			const double MacroOriginZ = static_cast<double>(MacroZ * MacroCells) * CellSizeMeters;
			const EArchetype Archetype = BackroomsArchetype(WorldSeed, MacroX, MacroZ);

			if (Archetype == EArchetype::HallPillars)
			{
				for (int32 PillarZ = 1; PillarZ <= 3; PillarZ += 2)
				{
					for (int32 PillarX = 1; PillarX <= 3; PillarX += 2)
					{
						AddColumn(
							Builder,
							MacroOriginX + PillarX * CellSizeMeters,
							MacroOriginZ + PillarZ * CellSizeMeters);
					}
				}
			}
			else if (Archetype == EArchetype::HallColumn)
			{
				AddColumn(Builder, MacroOriginX + 2.0 * CellSizeMeters, MacroOriginZ + 2.0 * CellSizeMeters);
			}
		}
	}

	UProceduralMeshComponent* Mesh = NewObject<UProceduralMeshComponent>(this);
	check(Mesh != nullptr);
	Mesh->SetupAttachment(SceneRoot);
	AddInstanceComponent(Mesh);
	Mesh->SetRelativeLocation(FVector(OriginX * 100.0, OriginZ * 100.0, 0.0));
	Mesh->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Mesh->SetGenerateOverlapEvents(false);
	Mesh->bUseAsyncCooking = false;
	Mesh->CastShadow = true;

	for (int32 SectionIndex = 0; SectionIndex < Sec_Count; ++SectionIndex)
	{
		const FSectionMesh& Section = Builder.Sections[SectionIndex];
		if (Section.Vertices.Num() == 0)
		{
			continue;
		}
		Mesh->CreateMeshSection_LinearColor(
			SectionIndex,
			Section.Vertices,
			Section.Triangles,
			Section.Normals,
			Section.UVs,
			TArray<FLinearColor>(),
			Section.Tangents,
			false);
		if (SectionMaterials.IsValidIndex(SectionIndex) && SectionMaterials[SectionIndex])
		{
			Mesh->SetMaterial(SectionIndex, SectionMaterials[SectionIndex]);
		}
	}

	Mesh->RegisterComponent();

	FBackroomsChunkData Data;
	Data.Coord = ChunkCoord;
	Data.Mesh = Mesh;
	Data.PanelPositions = MoveTemp(PanelPositions);
	LoadedChunks.Add(MoveTemp(Data));
	LoadedChunkCount = LoadedChunks.Num();
}

void AOpenBackroomsWorld::UnloadChunkAt(int32 Index)
{
	if (!LoadedChunks.IsValidIndex(Index))
	{
		return;
	}
	if (UProceduralMeshComponent* Mesh = LoadedChunks[Index].Mesh)
	{
		Mesh->DestroyComponent();
	}
	LoadedChunks.RemoveAtSwap(Index);
	LoadedChunkCount = LoadedChunks.Num();
	bLightsDirty = true;
}

void AOpenBackroomsWorld::UpdateStreaming()
{
	const FIntPoint PlayerChunk = GetPlayerChunk();
	const bool bChunkChanged = !bHasPlayerChunk || PlayerChunk != LastPlayerChunk;

	if (bChunkChanged)
	{
		LastPlayerChunk = PlayerChunk;
		bHasPlayerChunk = true;
		bLightsDirty = true;

		for (int32 Index = LoadedChunks.Num() - 1; Index >= 0; --Index)
		{
			if (ChebyshevDistance(LoadedChunks[Index].Coord, PlayerChunk) > ChunkUnloadRadius)
			{
				UnloadChunkAt(Index);
			}
		}

		PendingChunks.Reset();
		for (int32 DZ = -ChunkLoadingRadius; DZ <= ChunkLoadingRadius; ++DZ)
		{
			for (int32 DX = -ChunkLoadingRadius; DX <= ChunkLoadingRadius; ++DX)
			{
				const FIntPoint Coord(PlayerChunk.X + DX, PlayerChunk.Y + DZ);
				if (FindChunk(Coord) == nullptr && !PendingChunks.Contains(Coord))
				{
					PendingChunks.Add(Coord);
				}
			}
		}
		PendingChunks.Sort([&PlayerChunk](const FIntPoint& A, const FIntPoint& B)
		{
			return ChunkDistanceSquared(A, PlayerChunk) < ChunkDistanceSquared(B, PlayerChunk);
		});
	}

	// Build a small number of newly exposed chunks per frame to avoid hitches.
	int32 Budget = ChunksBuiltPerTick;
	while (Budget-- > 0 && PendingChunks.Num() > 0)
	{
		const FIntPoint Coord = PendingChunks[0];
		PendingChunks.RemoveAt(0);
		if (FindChunk(Coord) == nullptr)
		{
			BuildChunk(Coord);
			if (ChebyshevDistance(Coord, PlayerChunk) <= ActiveLightChunkRadius)
			{
				bLightsDirty = true;
			}
		}
	}

	if (bLightsDirty)
	{
		RefreshActiveLights();
		bLightsDirty = false;
	}
}

void AOpenBackroomsWorld::RefreshActiveLights()
{
	const FRotator LightRotation(-90.0f, 0.0f, 0.0f);
	int32 Used = 0;

	const auto FindChunkLocal = [this](const FIntPoint& Coord) -> FBackroomsChunkData*
	{
		for (FBackroomsChunkData& Data : LoadedChunks)
		{
			if (Data.Coord == Coord)
			{
				return &Data;
			}
		}
		return nullptr;
	};

	for (int32 DZ = -ActiveLightChunkRadius; DZ <= ActiveLightChunkRadius; ++DZ)
	{
		for (int32 DX = -ActiveLightChunkRadius; DX <= ActiveLightChunkRadius; ++DX)
		{
			const FIntPoint Coord(LastPlayerChunk.X + DX, LastPlayerChunk.Y + DZ);
			FBackroomsChunkData* Data = FindChunkLocal(Coord);
			if (!Data)
			{
				continue;
			}
			for (const FVector& Position : Data->PanelPositions)
			{
				if (Used >= PanelLights.Num())
				{
					break;
				}
				if (URectLightComponent* Light = PanelLights[Used])
				{
					Light->SetWorldLocationAndRotation(Position, LightRotation);
					Light->SetVisibility(true);
					Light->SetCastShadows(false);
				}
				++Used;
			}
		}
	}

	for (int32 Index = Used; Index < PanelLights.Num(); ++Index)
	{
		if (URectLightComponent* Light = PanelLights[Index])
		{
			Light->SetCastShadows(false);
			Light->SetVisibility(false);
		}
	}

	ActiveLightCount = Used;
	PanelLightCount = Used;
	ShadowedLightIndices.Reset();
	ShadowUpdateAccumulator = 1.0f;
}

void AOpenBackroomsWorld::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);

	UpdateStreaming();
	UpdatePanelShadows(DeltaSeconds);
}

void AOpenBackroomsWorld::UpdatePanelShadows(float DeltaSeconds)
{
	const int32 ActiveCount = FMath::Min(ActiveLightCount, PanelLights.Num());
	const int32 ShadowMode = CVarBackroomsShadows.GetValueOnGameThread();

	if (ShadowMode == 0)
	{
		if (ShadowedLightIndices.Num() > 0)
		{
			for (int32 Index : ShadowedLightIndices)
			{
				if (PanelLights.IsValidIndex(Index) && PanelLights[Index])
				{
					PanelLights[Index]->SetCastShadows(false);
				}
			}
			ShadowedLightIndices.Reset();
		}
		return;
	}

	if (ShadowMode == 2)
	{
		if (ShadowedLightIndices.Num() != ActiveCount)
		{
			for (int32 Index : ShadowedLightIndices)
			{
				if (PanelLights.IsValidIndex(Index) && PanelLights[Index])
				{
					PanelLights[Index]->SetCastShadows(false);
				}
			}
			for (int32 Index = 0; Index < ActiveCount; ++Index)
			{
				if (PanelLights[Index])
				{
					PanelLights[Index]->SetCastShadows(true);
				}
			}
			ShadowedLightIndices.Reset();
			for (int32 Index = 0; Index < ActiveCount; ++Index)
			{
				ShadowedLightIndices.Add(Index);
			}
		}
		return;
	}

	// Mode 1: keep dynamic shadows on only the nearest N active panel lights.
	ShadowUpdateAccumulator += DeltaSeconds;
	if (ShadowUpdateAccumulator < 0.2f && ShadowedLightIndices.Num() > 0)
	{
		return;
	}
	ShadowUpdateAccumulator = 0.0f;

	FVector CameraLocation = FVector::ZeroVector;
	if (const UWorld* World = GetWorld())
	{
		if (const APlayerController* PC = World->GetFirstPlayerController())
		{
			if (const APawn* Pawn = PC->GetPawn())
			{
				CameraLocation = Pawn->GetActorLocation();
			}
		}
	}

	const int32 DesiredCount = FMath::Clamp(
		CVarBackroomsShadowLightCount.GetValueOnGameThread(), 0, ActiveCount);
	TArray<TPair<float, int32>> Distances;
	Distances.Reserve(ActiveCount);
	for (int32 Index = 0; Index < ActiveCount; ++Index)
	{
		const URectLightComponent* Light = PanelLights[Index];
		if (!Light) { continue; }
		const float DistSq = static_cast<float>(FVector::DistSquared(Light->GetComponentLocation(), CameraLocation));
		Distances.Emplace(DistSq, Index);
	}
	Distances.Sort([](const TPair<float, int32>& A, const TPair<float, int32>& B)
	{
		return A.Key < B.Key;
	});

	TArray<int32> NewShadowed;
	NewShadowed.Reserve(DesiredCount);
	for (int32 Index = 0; Index < DesiredCount && Index < Distances.Num(); ++Index)
	{
		NewShadowed.Add(Distances[Index].Value);
	}

	for (int32 Index : ShadowedLightIndices)
	{
		if (!NewShadowed.Contains(Index) && PanelLights.IsValidIndex(Index) && PanelLights[Index])
		{
			PanelLights[Index]->SetCastShadows(false);
		}
	}
	for (int32 Index : NewShadowed)
	{
		if (!ShadowedLightIndices.Contains(Index) && PanelLights.IsValidIndex(Index) && PanelLights[Index])
		{
			PanelLights[Index]->SetCastShadows(true);
		}
	}
	ShadowedLightIndices = MoveTemp(NewShadowed);
}
