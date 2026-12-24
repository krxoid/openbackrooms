#include "OpenBackroomsPawn.h"

#include "Camera/CameraComponent.h"
#include "Components/SceneComponent.h"
#include "Engine/World.h"
#include "GameFramework/PlayerController.h"
#include "OpenBackroomsPlayerController.h"

namespace
{
	// Infinite world: spawn at the safe centre of the cell nearest the old
	// Java start (x=0, z=4.5 m), avoiding a wall line at x=0.
	const FVector InitialLocationCm(100.0, 500.0, 165.0);
	const FRotator InitialRotation(-0.0, -90.0, 0.0);
	constexpr float JavaVerticalFovDegrees = 70.0f;
	constexpr float MouseSensitivityDegreesPerPixel = 0.1f;
	constexpr float MaxPitchDegrees = 89.0f;
	constexpr float MoveSpeedCmPerSecond = 400.0f;
}

AOpenBackroomsPawn::AOpenBackroomsPawn()
{
	PrimaryActorTick.bCanEverTick = true;
	PrimaryActorTick.bStartWithTickEnabled = true;

	SceneRoot = CreateDefaultSubobject<USceneComponent>(TEXT("Root"));
	RootComponent = SceneRoot;

	Camera = CreateDefaultSubobject<UCameraComponent>(TEXT("Camera"));
	Camera->SetupAttachment(SceneRoot);
	Camera->SetRelativeLocation(FVector::ZeroVector);
	Camera->SetRelativeRotation(FRotator::ZeroRotator);
	Camera->bUsePawnControlRotation = false;
	Camera->bConstrainAspectRatio = false;
	Camera->bOverrideAspectRatioAxisConstraint = true;
	Camera->AspectRatioAxisConstraint = EAspectRatioAxisConstraint::AspectRatio_MaintainXFOV;
	Camera->SetFieldOfView(102.45f);
	Camera->SetPostProcessBlendWeight(1.0f);

	FPostProcessSettings& PP = Camera->PostProcessSettings;

	// Auto exposure with a generous range; tune bias after matching the Java
	// fixed exposure 1.0 look.
	PP.bOverride_AutoExposureMethod = true;
	PP.AutoExposureMethod = AEM_Histogram;
	PP.bOverride_AutoExposureBias = true;
	PP.AutoExposureBias = 0.0f;
	PP.bOverride_AutoExposureMinBrightness = true;
	PP.AutoExposureMinBrightness = -8.0f;
	PP.bOverride_AutoExposureMaxBrightness = true;
	PP.AutoExposureMaxBrightness = 12.0f;
	PP.bOverride_AutoExposureSpeedUp = true;
	PP.AutoExposureSpeedUp = 3.0f;
	PP.bOverride_AutoExposureSpeedDown = true;
	PP.AutoExposureSpeedDown = 2.0f;

	// Bloom is subtle; the Java shader uses threshold 1.2 and strength 0.035.
	PP.bOverride_BloomIntensity = true;
	PP.BloomIntensity = 0.15f;
	PP.bOverride_BloomThreshold = true;
	PP.BloomThreshold = 0.8f;
	PP.bOverride_LensFlareIntensity = true;
	PP.LensFlareIntensity = 0.0f;
	PP.bOverride_SceneFringeIntensity = true;
	PP.SceneFringeIntensity = 0.0f;
	PP.bOverride_VignetteIntensity = true;
	PP.VignetteIntensity = 0.0f;
	PP.bOverride_MotionBlurAmount = true;
	PP.MotionBlurAmount = 0.0f;
	PP.bOverride_FilmGrainIntensity = true;
	PP.FilmGrainIntensity = 0.0f;

	// Light warm office/fixture grade from fullscreen.frag after tone mapping.
	PP.bOverride_ColorSaturation = true;
	PP.ColorSaturation = FVector4(1.06, 1.06, 1.06, 1.0);
	PP.bOverride_ColorGain = true;
	PP.ColorGain = FVector4(1.035, 1.0, 0.955, 1.0);
}

void AOpenBackroomsPawn::BeginPlay()
{
	Super::BeginPlay();
	ApplyInitialView();
}

void AOpenBackroomsPawn::ApplyInitialView()
{
	if (bInitialViewApplied)
	{
		return;
	}

	SetActorLocationAndRotation(InitialLocationCm, InitialRotation);

	if (AOpenBackroomsPlayerController* PC = Cast<AOpenBackroomsPlayerController>(GetController()))
	{
		PC->SetControlRotation(InitialRotation);
		bInitialViewApplied = true;
	}
}

void AOpenBackroomsPawn::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);

	AOpenBackroomsPlayerController* PC = Cast<AOpenBackroomsPlayerController>(GetController());
	if (!PC)
	{
		return;
	}

	if (!bInitialViewApplied)
	{
		ApplyInitialView();
	}

	FRotator ControlRotation = PC->GetControlRotation();
	ControlRotation.Roll = 0.0f;

	if (PC->IsCursorCaptured())
	{
		float MouseX = 0.0f;
		float MouseY = 0.0f;
		PC->GetLookDelta(MouseX, MouseY);

		ControlRotation.Yaw += MouseX * MouseSensitivityDegreesPerPixel;
		// UE reports positive MouseY when moving the mouse up, matching Java's
		// screen-space deltaY being negative for an upward motion.
		ControlRotation.Pitch = FMath::Clamp(
			ControlRotation.Pitch + MouseY * MouseSensitivityDegreesPerPixel,
			-MaxPitchDegrees,
			MaxPitchDegrees);

		PC->SetControlRotation(ControlRotation);
	}

	SetActorRotation(ControlRotation);

	// Movement input matches App.java / Camera.java.
	float Forward = 0.0f;
	float Strafe = 0.0f;
	float Vertical = 0.0f;

	if (PC->IsInputKeyDown(EKeys::W)) { Forward += 1.0f; }
	if (PC->IsInputKeyDown(EKeys::S)) { Forward -= 1.0f; }
	if (PC->IsInputKeyDown(EKeys::D)) { Strafe += 1.0f; }
	if (PC->IsInputKeyDown(EKeys::A)) { Strafe -= 1.0f; }
	if (PC->IsInputKeyDown(EKeys::SpaceBar)) { Vertical += 1.0f; }
	if (PC->IsInputKeyDown(EKeys::LeftControl)) { Vertical -= 1.0f; }

	const FRotator YawRotation(0.0f, ControlRotation.Yaw, 0.0f);
	const FVector ForwardVector = ControlRotation.Vector();
	const FVector RightVector = FRotationMatrix(YawRotation).GetUnitAxis(EAxis::Y);
	const FVector WorldUp(0.0, 0.0, 1.0);

	FVector Move = ForwardVector * Forward + RightVector * Strafe + WorldUp * Vertical;
	if (Move.SizeSquared() > 1.0)
	{
		Move.Normalize();
	}

	SetActorLocation(GetActorLocation() + Move * MoveSpeedCmPerSecond * DeltaSeconds);
	UpdateCameraFieldOfView();
}

void AOpenBackroomsPawn::UpdateCameraFieldOfView()
{
	int32 ViewportWidth = 0;
	int32 ViewportHeight = 0;
	if (const APlayerController* PC = Cast<APlayerController>(GetController()))
	{
		PC->GetViewportSize(ViewportWidth, ViewportHeight);
	}

	if (ViewportWidth <= 0 || ViewportHeight <= 0 || !Camera)
	{
		return;
	}

	const float Aspect = static_cast<float>(ViewportWidth) / static_cast<float>(ViewportHeight);
	const float HalfVerticalRadians = FMath::DegreesToRadians(JavaVerticalFovDegrees * 0.5f);
	const float HorizontalFov = FMath::RadiansToDegrees(2.0f * FMath::Atan(FMath::Tan(HalfVerticalRadians) * Aspect));
	Camera->SetFieldOfView(HorizontalFov);
}
