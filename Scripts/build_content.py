"""
Generates the OpenBackrooms Unreal content assets.

Run through the editor commandlet:
  UnrealEditor-Cmd "<project>" -run=pythonscript \
      -Script="<project>/Scripts/build_content.py" -unattended -nullrhi

Imports the Java project's final PBR PNGs, creates the two-sided PBR master
material and its per-surface instances, creates the unlit emissive panel
material, and creates a blank startup map at /Game/Maps/Backrooms.
"""

import os
import traceback

import unreal


PROJECT_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
JAVA_TEXTURES = os.path.abspath(os.path.join(
    PROJECT_DIR, "..", "..", "IdeaProjects", "openbackrooms",
    "app", "src", "main", "resources", "textures"))

# Fallback search in case the workspace layout differs from the expected one.
if not os.path.isdir(JAVA_TEXTURES):
    JAVA_TEXTURES = os.path.join(os.path.expanduser("~"), "IdeaProjects", "openbackrooms",
                                 "app", "src", "main", "resources", "textures")

TEXTURE_ROOT = "/Game/Textures"
MATERIAL_ROOT = "/Game/Materials"
MAP_PATH = "/Game/Maps/Backrooms"

MEL = unreal.MaterialEditingLibrary
EAL = unreal.EditorAssetLibrary
ASSET_TOOLS = unreal.AssetToolsHelpers.get_asset_tools()

SURFACES = [
    # (surface key, display name, source folder, texture base)
    ("wallpaper", "Wallpaper", "wallpaper"),
    ("carpet", "Carpet", "carpet"),
    ("ceiling", "Ceiling", "ceiling"),
    ("default", "Default", "default"),
]


def log(message):
    unreal.log("[OpenBackrooms] " + str(message))


def fail(message):
    unreal.log_error("[OpenBackrooms] " + str(message))


def import_texture(source_file, destination_path, asset_name, compression, srgb):
    factory = unreal.TextureFactory()
    factory.set_editor_property("compression_settings", compression)

    task = unreal.AssetImportTask()
    task.set_editor_property("filename", source_file)
    task.set_editor_property("destination_path", destination_path)
    task.set_editor_property("destination_name", asset_name)
    task.set_editor_property("automated", True)
    task.set_editor_property("replace_existing", True)
    task.set_editor_property("replace_existing_settings", False)
    task.set_editor_property("save", False)
    task.set_editor_property("factory", factory)

    log("Importing %s -> %s/%s" % (source_file, destination_path, asset_name))
    ASSET_TOOLS.import_asset_tasks([task])

    asset_path = "%s/%s.%s" % (destination_path, asset_name, asset_name)
    texture = EAL.load_asset(asset_path)
    if texture is None:
        fail("Import failed for " + asset_path)
        return None

    # Enforce compression / colour space explicitly after import as well.
    texture.set_editor_property("compression_settings", compression)
    texture.set_editor_property("srgb", srgb)
    texture.set_editor_property("lod_group", unreal.TextureGroup.TEXTUREGROUP_WORLD)
    EAL.save_loaded_asset(texture, False)
    return texture


def import_all_textures():
    textures = {}
    for key, display, folder in SURFACES:
        source_dir = os.path.join(JAVA_TEXTURES, folder)
        destination = "%s/%s" % (TEXTURE_ROOT, display)

        albedo_src = os.path.join(source_dir, "albedo_final.png")
        normal_src = os.path.join(source_dir, "normal_final.png")
        rough_src = os.path.join(source_dir, "roughness_final.png")

        albedo = import_texture(
            albedo_src, destination, "T_%s_Albedo" % display,
            unreal.TextureCompressionSettings.TC_DEFAULT,
            True)
        normal = import_texture(
            normal_src, destination, "T_%s_Normal" % display,
            unreal.TextureCompressionSettings.TC_NORMALMAP,
            False)
        roughness = import_texture(
            rough_src, destination, "T_%s_Roughness" % display,
            unreal.TextureCompressionSettings.TC_MASKS,
            False)

        if not (albedo and normal and roughness):
            raise RuntimeError("Failed importing textures for %s" % display)

        textures[key] = {
            "albedo": albedo,
            "normal": normal,
            "roughness": roughness,
        }
    return textures


def delete_existing_asset(asset_path):
    if EAL.does_asset_exist(asset_path):
        try:
            EAL.delete_asset(asset_path)
        except Exception as exc:
            log("Could not delete %s: %s" % (asset_path, exc))


def create_master_material(textures):
    master_path = "%s/M_Backrooms" % MATERIAL_ROOT
    delete_existing_asset(master_path)

    material = ASSET_TOOLS.create_asset(
        "M_Backrooms", MATERIAL_ROOT, unreal.Material, unreal.MaterialFactoryNew())
    if material is None:
        raise RuntimeError("Could not create M_Backrooms")

    # Start from a clean graph if the asset already existed from an earlier run.
    MEL.delete_all_material_expressions(material)
    material.set_editor_property("two_sided", True)
    material.set_editor_property("blend_mode", unreal.BlendMode.BLEND_OPAQUE)
    material.set_editor_property("shading_model", unreal.MaterialShadingModel.MSM_DEFAULT_LIT)

    white_tex = unreal.load_asset("/Engine/EngineResources/WhiteSquareTexture")
    default_normal = textures["wallpaper"]["normal"]
    default_roughness = textures["wallpaper"]["roughness"]

    # Base color.
    base_param = MEL.create_material_expression(
        material, unreal.MaterialExpressionTextureSampleParameter2D, -700, -260)
    base_param.set_editor_property("parameter_name", "BaseColorTexture")
    base_param.set_editor_property("texture", white_tex)
    base_param.set_editor_property("sampler_type", unreal.MaterialSamplerType.SAMPLERTYPE_COLOR)
    if not MEL.connect_material_property(base_param, "RGB", unreal.MaterialProperty.MP_BASE_COLOR):
        raise RuntimeError("Could not connect BaseColor")

    # Tangent-space normal map (blue > 127, standard OpenGL/tangent layout).
    normal_param = MEL.create_material_expression(
        material, unreal.MaterialExpressionTextureSampleParameter2D, -700, 20)
    normal_param.set_editor_property("parameter_name", "NormalTexture")
    normal_param.set_editor_property("texture", default_normal)
    normal_param.set_editor_property("sampler_type", unreal.MaterialSamplerType.SAMPLERTYPE_NORMAL)
    if not MEL.connect_material_property(normal_param, "RGB", unreal.MaterialProperty.MP_NORMAL):
        raise RuntimeError("Could not connect Normal")

    # Roughness is the red channel of a linear mask texture.
    rough_param = MEL.create_material_expression(
        material, unreal.MaterialExpressionTextureSampleParameter2D, -700, 300)
    rough_param.set_editor_property("parameter_name", "RoughnessTexture")
    rough_param.set_editor_property("texture", default_roughness)
    rough_param.set_editor_property("sampler_type", unreal.MaterialSamplerType.SAMPLERTYPE_MASKS)
    if not MEL.connect_material_property(rough_param, "R", unreal.MaterialProperty.MP_ROUGHNESS):
        raise RuntimeError("Could not connect Roughness")

    # Metallic is zero for all Java materials; UE's default metallic input is 0.

    errors = MEL.recompile_material(material)
    if errors:
        fail("M_Backrooms compile errors: " + "; ".join(str(e) for e in errors))
    EAL.save_loaded_asset(material, False)
    log("Created master material M_Backrooms")
    return material


def create_material_instance(master, name, textures_for_surface):
    asset_path = "%s/%s" % (MATERIAL_ROOT, name)
    delete_existing_asset(asset_path)
    instance = ASSET_TOOLS.create_asset(
        name, MATERIAL_ROOT, unreal.MaterialInstanceConstant,
        unreal.MaterialInstanceConstantFactoryNew())
    if instance is None:
        raise RuntimeError("Could not create " + name)

    MEL.set_material_instance_parent(instance, master)
    MEL.set_material_instance_texture_parameter_value(instance, "BaseColorTexture", textures_for_surface["albedo"])
    MEL.set_material_instance_texture_parameter_value(instance, "NormalTexture", textures_for_surface["normal"])
    MEL.set_material_instance_texture_parameter_value(instance, "RoughnessTexture", textures_for_surface["roughness"])
    MEL.update_material_instance(instance)
    EAL.save_loaded_asset(instance, False)
    log("Created material instance " + name)
    return instance


def create_light_panel_material():
    asset_path = "%s/M_LightPanel" % MATERIAL_ROOT
    delete_existing_asset(asset_path)

    material = ASSET_TOOLS.create_asset(
        "M_LightPanel", MATERIAL_ROOT, unreal.Material, unreal.MaterialFactoryNew())
    if material is None:
        raise RuntimeError("Could not create M_LightPanel")

    MEL.delete_all_material_expressions(material)
    material.set_editor_property("two_sided", True)
    material.set_editor_property("blend_mode", unreal.BlendMode.BLEND_OPAQUE)
    material.set_editor_property("shading_model", unreal.MaterialShadingModel.MSM_UNLIT)

    # Java LIGHT_PANEL: emission (1.0, 0.94, 0.78) * 5.0, visible directly.
    emission = unreal.LinearColor(5.0, 4.7, 3.9, 1.0)
    color_expr = MEL.create_material_expression(
        material, unreal.MaterialExpressionVectorParameter, -400, 0)
    color_expr.set_editor_property("parameter_name", "EmissionColor")
    color_expr.set_editor_property("default_value", emission)
    if not MEL.connect_material_property(color_expr, "", unreal.MaterialProperty.MP_EMISSIVE_COLOR):
        raise RuntimeError("Could not connect EmissionColor")

    errors = MEL.recompile_material(material)
    if errors:
        fail("M_LightPanel compile errors: " + "; ".join(str(e) for e in errors))
    EAL.save_loaded_asset(material, False)
    log("Created emissive panel material M_LightPanel")
    return material


def create_startup_map():
    level_subsystem = None
    try:
        level_subsystem = unreal.get_editor_subsystem(unreal.LevelEditorSubsystem)
    except Exception as exc:
        log("LevelEditorSubsystem unavailable: %s" % exc)

    if level_subsystem is not None:
        delete_existing_asset(MAP_PATH)
        try:
            ok = level_subsystem.new_level(MAP_PATH)
            if ok:
                saved = level_subsystem.save_current_level()
                log("Created startup map %s (saved=%s)" % (MAP_PATH, saved))
                return True
            fail("LevelEditorSubsystem.new_level returned False")
        except Exception:
            fail("LevelEditorSubsystem map creation failed:\n" + traceback.format_exc())

    # Fallback for older editor scripting surface.
    try:
        if hasattr(unreal, "EditorLevelLibrary"):
            unreal.EditorLevelLibrary.new_level(MAP_PATH)
            unreal.EditorLevelLibrary.save_current_level()
            log("Created startup map via EditorLevelLibrary: " + MAP_PATH)
            return True
    except Exception:
        fail("EditorLevelLibrary map creation failed:\n" + traceback.format_exc())

    return False


def main():
    log("Project dir: " + PROJECT_DIR)
    log("Java textures: " + JAVA_TEXTURES)
    if not os.path.isdir(JAVA_TEXTURES):
        raise RuntimeError("Texture source directory not found: " + JAVA_TEXTURES)

    textures = import_all_textures()
    master = create_master_material(textures)

    for key, display, _folder in SURFACES:
        if key == "default":
            continue
        create_material_instance(master, "MI_" + display, textures[key])

    create_light_panel_material()
    create_startup_map()

    # Persist all modified packages.
    try:
        unreal.EditorLoadingAndSavingUtils.save_dirty_packages(True, True)
    except Exception as exc:
        log("save_dirty_packages warning: %s" % exc)

    log("Content generation complete.")


try:
    main()
except Exception:
    fail("Content generation failed:\n" + traceback.format_exc())
    raise
