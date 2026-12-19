<screen id="graphics">
  <brand id="brand">
    <label id="brandScreen" text="画面设置" en="Graphics settings"/>
    <label id="brandVersion" text="v1.1.0" en="v1.1.0"/>
    <label id="pendingSuffix" text="项未应用" en="unapplied"/>
  </brand>
  <preview id="preview">
    <label id="previewTag" text="实时预览" en="Live preview"/>
    <button id="peek" text="按住查看" en="Peek"/>
    <label id="peekKey" text="Alt" en="Alt"/>
    <button id="compare" text="对比原画" en="Compare"/>
  </preview>
  <info id="info">
    <label id="infoValue" text="当前值" en="Value"/>
    <label id="infoDefault" text="默认值" en="Default"/>
    <label id="infoRange" text="范围" en="Range"/>
    <label id="infoDepends" text="依赖" en="Depends on"/>
    <label id="infoNone" text="无" en="None"/>
    <label id="infoModified" text="已修改" en="Modified"/>
    <label id="infoStaged" text="未应用" en="Unapplied"/>
    <label id="infoExpand" text="点击或按 H 展开全文" en="Click or press H for full text"/>
    <label id="infoCollapse" text="点击或按 H 收起" en="Click or press H to fold"/>
  </info>
  <console id="console">
    <header id="header">
      <label id="search" text="搜索设置" en="Search"/>
      <label id="searchResults" text="搜索结果" en="Search results"/>
      <label id="heroTagline" text="硬件光追 · 光照 · 阴影 · 介质" en="Hardware RT · lighting · shadows · media"/>
      <label id="resetLabel" text="重置" en="Reset"/>
      <button id="language" action="language" text="EN" en="中"/>
    </header>
    <tabs id="tabs">
      <page id="general" text="通用" en="Common">
        <group id="essentials" text="常用" en="Essentials">
          <row setting="rt"/>
          <row setting="renderDistance"/>
          <row setting="simulationDistance"/>
          <row setting="qualityProfile"/>
          <row setting="shadowScale"/>
          <row setting="frameGeneration"/>
          <row setting="framerateLimit"/>
          <row setting="enableVsync"/>
        </group>
        <group id="view" text="画面与视角" en="Display &amp; view"/>
      </page>
      <page id="quality" text="画质" en="Detail">
        <group id="qualityGroup" text="画质" en="Quality"/>
        <group id="texture" text="纹理" en="Textures"/>
      </page>
      <page id="raytracing" text="光追" en="RT">
        <group id="lighting" text="光源" en="Lighting"/>
        <group id="shadows" text="阴影" en="Shadows"/>
      </page>
      <page id="performance" text="性能" en="Speed">
        <group id="output" text="输出" en="Output"/>
        <group id="chunks" text="区块" en="Chunks"/>
        <group id="geometry" text="几何" en="Geometry"/>
      </page>
      <page id="materials" text="材质" en="Mats">
        <group id="media" text="介质" en="Media"/>
        <group id="atmosphere" text="大气" en="Atmosphere"/>
      </page>
      <page id="camera" text="摄影" en="Camera">
        <group id="lens" text="镜头" en="Lens"/>
        <group id="exposure" text="曝光" en="Exposure"/>
        <group id="film" text="胶片" en="Film"/>
      </page>
      <page id="advanced" text="高级" en="Expert">
        <group id="interface" text="界面" en="Interface"/>
        <group id="effects" text="效果" en="Effects"/>
        <group id="compat" text="兼容性" en="Compatibility"/>
      </page>
    </tabs>
    <list id="list"/>
    <footer id="footer">
      <button id="apply" action="apply" text="应用" en="Apply"/>
      <button id="undo" action="undo" text="撤销" en="Undo"/>
      <button id="reset" action="reset" text="重置本页" en="Reset page"/>
      <action id="resetAll" action="resetAll" text="重置全部" en="Reset all"/>
      <button id="vanilla" action="vanilla" text="打开原版" en="Vanilla menu"/>
      <button id="done" action="done" text="完成" en="Done"/>
      <label id="resetAllHint" text="Shift + 重置本页 = 重置全部" en="Shift + Reset page = Reset all"/>
    </footer>
  </console>
</screen>
